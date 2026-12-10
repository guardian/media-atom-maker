package util

import com.gu.media.iconik.{
  IconikCredentials,
  IconikFile,
  IconikFileClient,
  IconikRequestFailure
}
import com.gu.media.logging.Logging
import com.gu.media.model.MediaAtom
import com.gu.media.upload.model.{Upload, UploadRequest}
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.model.PutObjectRequest

import java.net.URI
import java.net.http.HttpResponse.BodyHandlers
import java.net.http.{HttpClient, HttpRequest}
import java.util.concurrent.{Executors, ThreadFactory}
import scala.concurrent.{ExecutionContext, Future, blocking}
import scala.util.control.NonFatal

case class StartedIconikUpload(
    uploadId: String,
    version: Long,
    filename: String,
    size: Long
)

// Starts a self-hosted upload for an atom using a file stored in Iconik. The
// upload pipeline normally receives its chunks from the browser; here MAM
// copies them from Iconik's pre-signed S3 URL into the same upload bucket keys.
class IconikFileUploader(
    awsConfig: AWSConfig,
    stepFunctions: StepFunctions,
    iconikFileClient: IconikFileClient,
    iconikCredentials: IconikCredentials
) extends Logging {
  private val assetVersionManager =
    new AssetVersionManager(awsConfig, AssetClaimSource.UploadPipeline)

  private val httpClient =
    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()

  private val copyContext: ExecutionContext =
    ExecutionContext.fromExecutor(
      Executors.newFixedThreadPool(
        2,
        new ThreadFactory {
          override def newThread(r: Runnable): Thread = {
            val thread = new Thread(r, "iconik-file-copy")
            thread.setDaemon(true)
            thread
          }
        }
      )
    )

  // Completes once the upload has started. The file copy carries on in the
  // background; its progress is visible via GET /api/uploads?atomId=...
  def start(
      atom: MediaAtom,
      iconikAssetId: String,
      file: IconikFile,
      userEmail: String
  )(implicit
      executionContext: ExecutionContext
  ): Future[Either[String, StartedIconikUpload]] =
    iconikFileClient
      .getFileDownloadUrl(iconikAssetId, file.id, iconikCredentials)
      .map {
        case Left(failure: IconikRequestFailure) => Left(failure.message)
        case Right(url) =>
          try {
            val version = assetVersionManager
              .claimThisOrNextAvailableVersion(
                atom.id,
                1L,
                userEmail,
                Some(file.name)
              )
              .left
              .map(_.message)

            version.map { assetVersion =>
              val built = UploadBuilder.build(
                atom,
                userEmail,
                assetVersion,
                UploadRequest(atom.id, file.name, file.size, selfHost = true),
                awsConfig
              )
              val upload = built.copy(metadata =
                built.metadata.copy(iconikSourceAssetId = Some(iconikAssetId))
              )
              stepFunctions.start(upload)
              log.info(
                s"Started upload ${upload.id} for atom ${atom.id} from Iconik file ${file.id} of asset $iconikAssetId (${file.size} bytes)"
              )

              Future(blocking(copy(upload, url)))(copyContext).failed.foreach {
                error =>
                  log.error(
                    s"Failed to copy Iconik file ${file.id} into upload ${upload.id}",
                    error
                  )
              }(copyContext)

              StartedIconikUpload(upload.id, assetVersion, file.name, file.size)
            }
          } catch {
            case NonFatal(error) =>
              log.error(
                s"Failed to start upload for atom ${atom.id} from Iconik file ${file.id}",
                error
              )
              Left(s"Failed to start upload: ${error.getMessage}")
          }
      }

  private def copy(upload: Upload, url: String): Unit = {
    val response = httpClient.send(
      HttpRequest.newBuilder(URI.create(url)).GET().build(),
      BodyHandlers.ofInputStream()
    )
    val in = response.body()

    try {
      if (response.statusCode() != 200) {
        throw new IllegalStateException(
          s"Iconik download URL returned HTTP ${response.statusCode()}"
        )
      }

      // The stream is read sequentially, one part at a time
      upload.parts.foreach { part =>
        val request = PutObjectRequest
          .builder()
          .bucket(upload.metadata.bucket)
          .key(part.key)
          .build()
        awsConfig.s3Client.putObject(
          request,
          RequestBody.fromInputStream(in, part.end - part.start)
        )
      }
      log.info(s"Copied Iconik file into all parts of upload ${upload.id}")
    } finally {
      in.close()
    }
  }
}
