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

  def start(atom: MediaAtom, asset: IconikAsset, user: PandaUser): Unit =
    asset.thumbnailKeyframe match {
      case None =>
        log.info(
          s"Iconik asset ${asset.id} has no keyframe to use as thumbnail"
        )
      case Some(keyframe) =>
        Future(blocking(copyToAtom(atom, asset.id, keyframe, user)))(
          executionContext
        ).failed.foreach { error =>
          log.error(
            s"Failed to set thumbnail of atom ${atom.id} from keyframe ${keyframe.id} of Iconik asset ${asset.id}",
            error
          )
        }(executionContext)
    }

  private def copyToAtom(
      atom: MediaAtom,
      assetId: String,
      keyframe: IconikKeyframe,
      user: PandaUser
  ): Unit = {
    val response = httpClient.send(
      HttpRequest.newBuilder(URI.create(keyframe.url.get)).GET().build(),
      BodyHandlers.ofByteArray()
    )
    if (response.statusCode() != 200) {
      throw new IllegalStateException(
        s"Iconik keyframe URL returned HTTP ${response.statusCode()}"
      )
    }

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
      RequestBody.fromBytes(response.body())
    )

    val image = imageUtil
      .getS3Image(bucket, key, origin)
      .getOrElse(
        throw new IllegalStateException(
          s"Could not read the copied thumbnail s3://$bucket/$key"
        )
      )

    val thriftAtom = stores.preview.getAtom(atom.id) match {
      case Right(found) => found
      case Left(error) =>
        throw new IllegalStateException(
          s"Could not load atom ${atom.id}: ${error.msg}"
        )
    }
    val latest = MediaAtom.fromThrift(
      thriftAtom,
      stores.mediaAtomPublishSettingsStore.get(atom.id)
    )
    UpdateAtomCommand(
      atom.id,
      latest.copy(posterImage = Some(image)),
      stores,
      user,
      awsConfig
    ).process()

    log.info(
      s"Set thumbnail of atom ${atom.id} to $key from keyframe ${keyframe.id} of Iconik asset $assetId"
    )
  }
}
