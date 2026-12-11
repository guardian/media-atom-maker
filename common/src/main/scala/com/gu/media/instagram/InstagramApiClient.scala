package com.gu.media.instagram

import play.api.http.Status.OK
import play.api.libs.json.JsValue
import play.api.libs.ws.{WSClient, WSResponse}

import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

// Publishes videos as Reels through the Instagram Graph API. Publishing is in
// two steps: create a container (Instagram then fetches the video from its
// url), then publish the container once Instagram has finished processing it.
class InstagramApiClient(
    wsClient: WSClient,
    baseUrl: String = "https://graph.facebook.com/v23.0"
)(implicit executionContext: ExecutionContext) {

  def createReelContainer(
      videoUrl: String,
      caption: String,
      credentials: InstagramCredentials
  ): Future[Either[InstagramRequestFailure, String]] =
    post(
      s"$baseUrl/${credentials.accountId}/media",
      Map(
        "media_type" -> "REELS",
        "video_url" -> videoUrl,
        "caption" -> caption
      ),
      credentials,
      "create the Instagram container"
    ).map(_.flatMap(json => readString(json, "id", "container id")))

  def getContainerStatus(
      containerId: String,
      credentials: InstagramCredentials
  ): Future[Either[InstagramRequestFailure, InstagramContainerStatus]] =
    get(
      s"$baseUrl/$containerId",
      Map("fields" -> "status_code,status"),
      credentials,
      "get the Instagram container status"
    ).map(
      _.flatMap(json =>
        readString(json, "status_code", "container status").map(code =>
          InstagramContainerStatus(code, (json \ "status").asOpt[String])
        )
      )
    )

  def publish(
      containerId: String,
      credentials: InstagramCredentials
  ): Future[Either[InstagramRequestFailure, InstagramMedia]] =
    post(
      s"$baseUrl/${credentials.accountId}/media_publish",
      Map("creation_id" -> containerId),
      credentials,
      "publish the Instagram container"
    ).flatMap {
      case Left(failure) => Future.successful(Left(failure))
      case Right(json) =>
        readString(json, "id", "media id") match {
          case Left(failure)  => Future.successful(Left(failure))
          case Right(mediaId) =>
            // The post is live at this point, so a missing permalink isn't a failure
            getPermalink(mediaId, credentials).map(permalink =>
              Right(InstagramMedia(mediaId, permalink))
            )
        }
    }

  private def getPermalink(
      mediaId: String,
      credentials: InstagramCredentials
  ): Future[Option[String]] =
    get(
      s"$baseUrl/$mediaId",
      Map("fields" -> "permalink"),
      credentials,
      "get the Instagram permalink"
    ).map(_.toOption.flatMap(json => (json \ "permalink").asOpt[String]))

  private def post(
      url: String,
      fields: Map[String, String],
      credentials: InstagramCredentials,
      action: String
  ): Future[Either[InstagramRequestFailure, JsValue]] =
    handle(
      wsClient
        .url(url)
        .post(
          (fields + ("access_token" -> credentials.token))
            .map { case (key, value) => key -> Seq(value) }
        ),
      action
    )

  private def get(
      url: String,
      query: Map[String, String],
      credentials: InstagramCredentials,
      action: String
  ): Future[Either[InstagramRequestFailure, JsValue]] =
    handle(
      wsClient
        .url(url)
        .addQueryStringParameters(
          (query + ("access_token" -> credentials.token)).toSeq: _*
        )
        .get(),
      action
    )

  private def handle(
      request: Future[WSResponse],
      action: String
  ): Future[Either[InstagramRequestFailure, JsValue]] =
    request
      .map { response =>
        if (response.status == OK) Right(response.json)
        else
          // Never includes the request, which carries the access token
          Left(
            InstagramRequestFailure(
              s"Instagram failed to $action (HTTP ${response.status}): ${errorMessage(response)}"
            )
          )
      }
      .recover { case NonFatal(error) =>
        Left(
          InstagramRequestFailure(s"Failed to $action", Some(error))
        )
      }

  private def errorMessage(response: WSResponse): String =
    scala.util
      .Try((response.json \ "error" \ "message").asOpt[String])
      .toOption
      .flatten
      .getOrElse("no error message")

  private def readString(
      json: JsValue,
      field: String,
      description: String
  ): Either[InstagramRequestFailure, String] =
    (json \ field)
      .asOpt[String]
      .toRight(
        InstagramRequestFailure(s"Instagram returned no $description")
      )
}
