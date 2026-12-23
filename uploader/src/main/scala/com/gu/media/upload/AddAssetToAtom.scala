package com.gu.media.upload

import java.util.Date
import com.gu.atom.data.{PreviewDynamoDataStoreV2, VersionConflictError}
import com.gu.atom.publish.PreviewKinesisAtomPublisherV2
import com.gu.contentatom.thrift.atom.media.{
  AssetType,
  Asset => ThriftAsset,
  Platform => ThriftPlatform
}
import com.gu.contentatom.thrift.{
  ImageAssetDimensions => ThriftImageAssetDimensions
}
import com.gu.contentatom.thrift.{Atom, ContentAtomEvent, EventType}
import com.gu.media.aws.{DynamoAccess, KinesisAccess, S3Access, UploadAccess}
import com.gu.media.lambda.{LambdaBase, LambdaWithParams}
import com.gu.media.logging.Logging
import com.gu.media.model.{AuditMessage, VideoSource, YouTubeAsset}
import com.gu.media.upload.m3u8.Codecs
import com.gu.media.upload.mediaconvert.{
  JobSettingsBuilder,
  OutputGroupDefinition
}
import com.gu.media.upload.model.{
  MediaConvertEvent,
  MediaConvertOutputDetails,
  MediaConvertOutputGroupDetails,
  SelfHostedUploadMetadata,
  Upload
}
import com.gu.media.util.AspectRatio
import com.gu.media.util.MediaAtomHelpers._
import software.amazon.awssdk.services.s3.model.GetObjectRequest

import java.net.URI
import scala.annotation.tailrec
import scala.util.Try
import scala.util.control.NonFatal

class AddAssetToAtom
    extends LambdaWithParams[Upload, Upload]
    with LambdaBase
    with DynamoAccess
    with KinesisAccess
    with UploadAccess
    with S3Access
    with Logging {
  private val maxUpdateAttempts = 5

  private val selfHostedOrigin: String = getMandatoryString(
    "aws.upload.selfHostedOrigin"
  )

  private val store =
    new PreviewDynamoDataStoreV2(dynamoDbSdkV2, dynamoTableName)
  private val publisher = new PreviewKinesisAtomPublisherV2(
    previewKinesisStreamName,
    crossAccountKinesisClient
  )

  override def handle(upload: Upload): Upload = {
    val atomId = upload.metadata.pluto.atomId
    val user = getUser(upload.metadata.user)
    val assetVersion = upload.metadata.version
    val asset = getAsset(upload, assetVersion)

    val updated = saveAtom(atomId, user, asset, assetVersion)
    publishAtomUpdate(updated)
    AuditMessage(
      atomId,
      "Update",
      "media-atom-pipeline",
      Some(s"Added video asset")
    ).logMessage()

    upload
  }

  private def getAtom(id: String): Atom = {
    store.getAtom(id) match {
      case Right(atom) => atom
      case Left(err) =>
        throw new IllegalStateException(
          s"${err.getMessage}. Cannot add asset",
          err
        )
    }
  }

  private def saveAtom(
      atomId: String,
      user: com.gu.contentatom.thrift.User,
      asset: List[ThriftAsset],
      assetVersion: Long
  ): Atom = {
    @tailrec
    def attempt(remainingAttempts: Int): Atom = {
      val before = getAtom(atomId)
      val after = updateAtom(before, user) { mediaAtom =>
        addAssets(mediaAtom, asset, assetVersion)
      }

      store.updateAtom(after) match {
        case Right(saved) =>
          saved
        case Left(conflict: VersionConflictError) if remainingAttempts > 1 =>
          log.warn(
            s"Revision conflict updating atom $atomId in AddAssetToAtom; retrying (${remainingAttempts - 1} attempts left)",
            conflict
          )
          attempt(remainingAttempts - 1)
        case Left(error) =>
          throw new IllegalStateException(
            s"${error.getMessage}. Cannot add asset",
            error
          )
      }
    }

    attempt(maxUpdateAttempts)
  }

  private def publishAtomUpdate(atom: Atom): Unit = {
    val event = ContentAtomEvent(atom, EventType.Update, new Date().getTime)
    publisher.publishAtomEvent(event).recover { case NonFatal(e) => throw e }
  }

  private def getAsset(
      upload: Upload,
      version: Long
  ): List[ThriftAsset] = {
    (upload.metadata.asset, upload.metadata.runtime) match {
      case (Some(asset: YouTubeAsset), _) =>
        assetsFromYoutubeEvent(asset, version)

      case (_, SelfHostedUploadMetadata(_, Some(completeEvent))) =>
        assetsFromCompleteEvent(
          completeEvent,
          version,
          upload.metadata.hasAudio.getOrElse(true)
        )

      case _ =>
        throw new IllegalStateException("Missing asset")
    }
  }

  private def assetsFromYoutubeEvent(asset: YouTubeAsset, version: Long) = {
    List(
      ThriftAsset(
        AssetType.Video,
        version,
        asset.id,
        ThriftPlatform.Youtube,
        mimeType = None
      )
    )
  }

  private def assetsFromCompleteEvent(
      completeEvent: MediaConvertEvent,
      version: Long,
      hasAudio: Boolean
  ): List[ThriftAsset] = {
    val outputGroupsSettings = JobSettingsBuilder.getOutputGroups(hasAudio)
    val outputGroupsResults = completeEvent.detail.outputGroupDetails

    outputGroupAssets(
      outputGroupsSettings,
      outputGroupsResults,
      version,
      hasAudio
    ) ++
      outputAssets(outputGroupsSettings, outputGroupsResults, version, hasAudio)
  }

  private def playlistCodecs(playlistFilePath: String): Option[Set[String]] =
    Try {
      val uri = new URI(playlistFilePath)
      val bucketName = uri.getHost
      val key = uri.getPath.drop(
        1
      ) // drop the leading slash from the path to fit with S3 conventions
      val stream = s3Client.getObject(
        GetObjectRequest.builder().bucket(bucketName).key(key).build()
      )
      Codecs.extractCodecs(stream)
    }.toOption.filter(_.nonEmpty)

  private def outputGroupAssets(
      outputGroupsSettings: List[OutputGroupDefinition],
      outputGroupsResults: List[MediaConvertOutputGroupDetails],
      version: Long,
      hasAudio: Boolean
  ) =
    for {
      (settings, results) <- outputGroupsSettings.zip(outputGroupsResults)
      assetType <- settings.assetType.toList
      mimeType <- settings.mimeType.toList
      playlistFilePath <- results.playlistFilePaths.getOrElse(Nil)
    } yield ThriftAsset(
      assetType,
      version,
      urlEncodeSource(
        new URI(playlistFilePath).getPath.drop(
          1
        ), // drop the leading slash from the path to fit with S3 conventions
        selfHostedOrigin
      ),
      ThriftPlatform.Url,
      Some(mimeType),
      // HLS playlists can include multiple renditions with different resolutions, so we can't provide dimensions for the asset at this level
      dimensions = None,
      // HLS playlist videos may have different resolutions, but they should have the same aspect ratio.
      ratio(results.outputDetails.head),
      duration = whenVideo(
        assetType,
        results.outputDetails.map(_.durationInMs / 1000).maxOption
      ).flatten,
      hasAudio = whenVideo(assetType, hasAudio),
      codecs = playlistCodecs(playlistFilePath)
    )

  private def outputAssets(
      outputGroupsSettings: List[OutputGroupDefinition],
      outputGroupsResults: List[MediaConvertOutputGroupDetails],
      version: Long,
      hasAudio: Boolean
  ) =
    for {
      (outputGroupSettings, outputGroupResults) <- outputGroupsSettings.zip(
        outputGroupsResults
      )
      outputsSettings = outputGroupSettings.outputs
      outputsResults = outputGroupResults.outputDetails
      (outputSettings, outputResults) <- outputsSettings.zip(outputsResults)
      filePath <- first(outputResults.outputFilePaths)
      assetType <- outputSettings.assetType
      mimeType <- outputSettings.mimeType
    } yield ThriftAsset(
      assetType,
      version,
      urlEncodeSource(
        new URI(filePath).getPath.drop(1),
        selfHostedOrigin
      ),
      ThriftPlatform.Url,
      Some(mimeType),
      dimensions(outputResults),
      ratio(outputResults),
      duration = whenVideo(assetType, outputResults.durationInMs / 1000),
      hasAudio = whenVideo(assetType, hasAudio)
    )

  private def whenVideo[T](assetType: AssetType, value: T): Option[T] =
    Option.when(assetType == AssetType.Video)(value)

  private def first[T](collection: Option[List[T]]) =
    collection.flatMap(_.headOption)

  private def first[T](collection: List[T]) =
    collection.headOption

  private def ratio(outputDetails: MediaConvertOutputDetails) =
    for {
      videoDetails <- outputDetails.videoDetails
      h = videoDetails.heightInPx
      w = videoDetails.widthInPx
      ratio <- AspectRatio.calculate(w, h)
    } yield ratio.name

  private def dimensions(outputDetails: MediaConvertOutputDetails) =
    for {
      videoDetails <- outputDetails.videoDetails
      h = videoDetails.heightInPx
      w = videoDetails.widthInPx
    } yield ThriftImageAssetDimensions(h, w)
}
