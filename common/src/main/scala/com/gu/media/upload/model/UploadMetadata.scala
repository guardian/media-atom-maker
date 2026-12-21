package com.gu.media.upload.model

import com.gu.ai.x.play.json.Jsonx
import com.gu.ai.x.play.json.Encoders._
import play.api.libs.json.Format
import com.gu.media.model.{
  IconikData,
  PlutoSyncMetadataMessage,
  VideoAsset,
  VideoSource
}

case class UploadMetadata(
    user: String,
    bucket: String,
    region: String,
    title: String,
    pluto: PlutoSyncMetadataMessage,
    iconikData: Option[IconikData],
    runtime: RuntimeUploadMetadata,
    version: Long,
    selfHost: Boolean = false,
    asset: Option[VideoAsset] = None,
    originalFilename: Option[String] = None,
    startTimestamp: Long, // unix timestamp
    subtitleSource: Option[VideoSource] = None,
    subtitleVersion: Option[Long] = None,
    hasAudio: Option[Boolean] = None,
    // Set when the file was copied from an Iconik asset rather than uploaded by a user
    iconikSourceAssetId: Option[String] = None
)

sealed abstract class RuntimeUploadMetadata
case class YouTubeUploadMetadata(channel: String, uri: Option[String])
    extends RuntimeUploadMetadata
case class SelfHostedUploadMetadata(
    jobs: Option[List[String]] = None,
    completeEvent: Option[MediaConvertEvent] = None
) extends RuntimeUploadMetadata

object UploadMetadata {
  implicit val format: Format[UploadMetadata] =
    Jsonx.formatCaseClass[UploadMetadata]
}

object RuntimeUploadMetadata {
  implicit val youTubeFormat: Format[YouTubeUploadMetadata] =
    Jsonx.formatCaseClass[YouTubeUploadMetadata]
  implicit val selfHostedFormat: Format[SelfHostedUploadMetadata] =
    Jsonx.formatCaseClass[SelfHostedUploadMetadata]
  implicit val format: Format[RuntimeUploadMetadata] =
    Jsonx.formatSealed[RuntimeUploadMetadata]
}
