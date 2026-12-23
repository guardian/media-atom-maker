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
import java.util.concurrent.Executors
import scala.concurrent.{ExecutionContext, Future, blocking}
import scala.util.{Failure, Success, Try}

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
      Executors.newThreadPerTaskExecutor(
        Thread.ofVirtual().name("iconik-thumbnail-copy-", 0).factory()
      )
    )

  def start(
      atom: MediaAtom,
      asset: IconikAsset,
      user: PandaUser
  ): Future[Either[String, Unit]] =
    asset.thumbnailKeyframe match {
      case None =>
        log.info(
          s"Iconik asset ${asset.id} has no keyframe to use as thumbnail"
        )
        Future.successful(Left("The Iconik asset has no usable keyframe"))
      case Some(keyframe) =>
        def failure =
          s"Failed to set thumbnail of atom ${atom.id} from keyframe ${keyframe.id} of Iconik asset ${asset.id}"

        Future(blocking(copyToAtom(atom, asset.id, keyframe, user)))(
          executionContext
        ).recover { case error =>
          log.error(failure, error)
          Left(s"Unexpected error: ${error.getMessage}")
        }(executionContext)
          .andThen { case Success(Left(error)) =>
            log.error(s"$failure: $error")
          }(executionContext)
    }

  protected def downloadFromIconik(url: String): Either[String, Array[Byte]] = {
    val response = httpClient.send(
      HttpRequest.newBuilder(URI.create(url)).GET().build(),
      BodyHandlers.ofByteArray()
    )
    if (response.statusCode() == 200) Right(response.body())
    else Left(s"Iconik keyframe URL returned HTTP ${response.statusCode()}")
  }

  protected def loadAtom(atomId: String): Either[String, MediaAtom] =
    stores.preview
      .getAtom(atomId)
      .left
      .map(error => s"Could not load atom $atomId: ${error.msg}")
      .map(thriftAtom =>
        MediaAtom.fromThrift(
          thriftAtom,
          stores.mediaAtomPublishSettingsStore.get(atomId)
        )
      )

  protected def updateAtom(atom: MediaAtom, user: PandaUser): Unit =
    UpdateAtomCommand(atom.id, atom, stores, user, awsConfig).process()

  private def copyToAtom(
      atom: MediaAtom,
      assetId: String,
      keyframe: IconikKeyframe,
      user: PandaUser
  ): Either[String, Unit] =
    for {
      bytes <- downloadFromIconik(keyframe.url.get)
      key <- putInBucket(atom, keyframe, bytes)
      image <- imageUtil
        .getS3Image(bucket, key, origin)
        .toRight(s"Could not read the copied thumbnail s3://$bucket/$key")
      // Read the atom again so changes made since the upload started are kept
      latest <- loadAtom(atom.id)
    } yield {
      updateAtom(latest.copy(posterImage = Some(image)), user)

      log.info(
        s"Set thumbnail of atom ${atom.id} to $key from keyframe ${keyframe.id} of Iconik asset $assetId"
      )
    }

  // Returns the key the thumbnail was written to
  private def putInBucket(
      atom: MediaAtom,
      keyframe: IconikKeyframe,
      bytes: Array[Byte]
  ): Either[String, String] = {
    // The key must keep the date path and the marker
    val key = TranscoderOutputKey(
      atom.title,
      s"${keyframe.id}-$iconikThumbnailS3KeyMarker",
      Some("jpg"),
      Instant.now()
    ).toString

    Try(
      awsConfig.s3Client.putObject(
        PutObjectRequest
          .builder()
          .bucket(bucket)
          .key(key)
          .contentType("image/jpeg")
          .build(),
        RequestBody.fromBytes(bytes)
      )
    ).toEither
      .map(_ => key)
      .left
      .map { error =>
        log.error(s"Failed to write s3://$bucket/$key", error)
        s"Could not write the thumbnail to s3://$bucket/$key: ${error.getMessage}"
      }
  }
}
