package com.gu.media.instagram

import com.gu.media.model.Asset
import play.api.libs.json._

import scala.util.{Failure, Success, Try}

// Token of a system user that has been assigned the Instagram account, and
// the id of that Instagram account
case class InstagramCredentials(accountId: String, token: String)

object InstagramCredentials {
  def fromSecret(secret: String): InstagramCredentials =
    Try(Json.parse(secret)) match {
      case Success(json: JsObject) =>
        InstagramCredentials(
          required(json, "account-id"),
          required(json, "token")
        )
      case Success(_) =>
        throw new IllegalStateException(
          "Instagram credentials secret must be a JSON object"
        )
      case Failure(error) =>
        throw new IllegalStateException(
          "Instagram credentials secret is not valid JSON",
          error
        )
    }

  private def required(json: JsObject, name: String): String =
    (json \ name)
      .asOpt[String]
      .map(_.trim)
      .filter(_.nonEmpty)
      .getOrElse(
        throw new IllegalStateException(
          s"Instagram credentials secret is missing '$name'"
        )
      )
}

case class InstagramRequestFailure(
    message: String,
    cause: Option[Throwable] = None
)

// Instagram reports the progress of the video it fetched, e.g. IN_PROGRESS,
// FINISHED or ERROR
case class InstagramContainerStatus(code: String, detail: Option[String]) {
  def isFinished: Boolean = code == "FINISHED"
  def isFailed: Boolean = code == "ERROR" || code == "EXPIRED"
}

case class InstagramMedia(id: String, permalink: Option[String])

object InstagramPost {
  val MaxCaptionLength = 2200

  def caption(title: String, description: Option[String]): String =
    (Seq(title) ++ description)
      .map(_.trim)
      .filter(_.nonEmpty)
      .mkString("\n\n")
      .take(MaxCaptionLength)

  // Self hosted mp4 assets are identified by their public url. Only the
  // atom's active version is used, as other versions may be out of date.
  def videoUrl(
      assets: List[Asset],
      activeVersion: Option[Long]
  ): Option[String] =
    assets
      .find(asset =>
        asset.mimeType.contains("video/mp4") &&
          activeVersion.contains(asset.version)
      )
      .map(_.id)
}
