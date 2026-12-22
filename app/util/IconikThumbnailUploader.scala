package util

import com.gu.media.iconik.{IconikAsset, IconikKeyframe}
import com.gu.media.logging.Logging
import com.gu.media.model.MediaAtom
import com.gu.media.upload.TranscoderOutputKey
import com.gu.pandomainauth.model.{User => PandaUser}
import data.DataStores
import model.commands.UpdateAtomCommand
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.model.PutObjectRequest

import java.net.URI
import java.net.http.HttpResponse.BodyHandlers
import java.net.http.{HttpClient, HttpRequest}
import java.time.Instant
import java.util.concurrent.{Executors, ThreadFactory}
import scala.concurrent.{ExecutionContext, Future, blocking}
import scala.util.Failure

// Copies the thumbnail of an Iconik asset into the MediaConvert destination
// bucket, so it is served from the same host as the atom's videos, and sets it
// as the atom's thumbnail image.
class IconikThumbnailUploader(
    awsConfig: AWSConfig,
    stores: DataStores,
    imageUtil: S3ImageUtil
) extends Logging {
  private lazy val bucket =
    awsConfig.getMandatoryString("aws.mediaconvert.destinationBucket")

  // MAM is only allowed to write keys containing this marker to the bucket
  private lazy val iconikThumbnailS3KeyMarker = "iconik-keyframe"

  private lazy val origin =
    awsConfig.getMandatoryString("aws.upload.selfHostedOrigin").stripSuffix("/")

  private val httpClient =
    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()

  private val executionContext: ExecutionContext =
    ExecutionContext.fromExecutor(
      Executors.newSingleThreadExecutor(new ThreadFactory {
        override def newThread(r: Runnable): Thread = {
          val thread = new Thread(r, "iconik-thumbnail-copy")
          thread.setDaemon(true)
          thread
        }
      })
    )

  // The result is for tests; callers don't need to wait for it, and failures
  // are logged here
  def start(
      atom: MediaAtom,
      asset: IconikAsset,
      user: PandaUser
  ): Future[Unit] =
    asset.thumbnailKeyframe match {
      case None =>
        log.info(
          s"Iconik asset ${asset.id} has no keyframe to use as thumbnail"
        )
        Future.successful(())
      case Some(keyframe) =>
        Future(blocking(copyToAtom(atom, asset.id, keyframe, user)))(
          executionContext
        ).andThen { case Failure(error) =>
          log.error(
            s"Failed to set thumbnail of atom ${atom.id} from keyframe ${keyframe.id} of Iconik asset ${asset.id}",
            error
          )
        }(executionContext)
    }

  protected def downloadFromIconik(url: String): Array[Byte] = {
    val response = httpClient.send(
      HttpRequest.newBuilder(URI.create(url)).GET().build(),
      BodyHandlers.ofByteArray()
    )
    if (response.statusCode() != 200) {
      throw new IllegalStateException(
        s"Iconik keyframe URL returned HTTP ${response.statusCode()}"
      )
    }
    response.body()
  }

  protected def loadAtom(atomId: String): MediaAtom = {
    val thriftAtom = stores.preview.getAtom(atomId) match {
      case Right(found) => found
      case Left(error) =>
        throw new IllegalStateException(
          s"Could not load atom $atomId: ${error.msg}"
        )
    }
    MediaAtom.fromThrift(
      thriftAtom,
      stores.mediaAtomPublishSettingsStore.get(atomId)
    )
  }

  protected def updateAtom(atom: MediaAtom, user: PandaUser): Unit =
    UpdateAtomCommand(atom.id, atom, stores, user, awsConfig).process()

  private def copyToAtom(
      atom: MediaAtom,
      assetId: String,
      keyframe: IconikKeyframe,
      user: PandaUser
  ): Unit = {
    val bytes = downloadFromIconik(keyframe.url.get)

    // The key must keep the date path and the marker
    val key = TranscoderOutputKey(
      atom.title,
      s"${keyframe.id}-$iconikThumbnailS3KeyMarker",
      Some("jpg"),
      Instant.now()
    ).toString

    awsConfig.s3Client.putObject(
      PutObjectRequest
        .builder()
        .bucket(bucket)
        .key(key)
        .contentType("image/jpeg")
        .build(),
      RequestBody.fromBytes(bytes)
    )

    val image = imageUtil
      .getS3Image(bucket, key, origin)
      .getOrElse(
        throw new IllegalStateException(
          s"Could not read the copied thumbnail s3://$bucket/$key"
        )
      )

    // Read the atom again so changes made since the upload started are kept
    updateAtom(loadAtom(atom.id).copy(posterImage = Some(image)), user)

    log.info(
      s"Set thumbnail of atom ${atom.id} to $key from keyframe ${keyframe.id} of Iconik asset $assetId"
    )
  }
}
