package util

import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.pattern.after
import play.api.libs.json.JsValue
import play.api.libs.ws.WSClient

import scala.concurrent.duration._
import scala.concurrent.{ExecutionContext, Future}

case class InstagramCredentials(accessToken: String, userId: String)

class InstagramClient(
    wsClient: WSClient,
    credentials: InstagramCredentials,
    actorSystem: ActorSystem
)(implicit ec: ExecutionContext) {
  private val baseUrl = "https://graph.facebook.com/v27.0"
  private val maxStatusChecks = 30
  private val statusCheckInterval = 10.seconds

  // Instagram processes the video asynchronously, so the container has to reach
  // FINISHED before it can be published.
  def publishVideo(videoUrl: String, caption: String): Future[JsValue] =
    for {
      containerId <- createContainer(videoUrl, caption)
      _ <- waitUntilFinished(containerId, maxStatusChecks)
      mediaId <- publish(containerId)
      permalink <- get(mediaId, "permalink")
    } yield permalink

  private def createContainer(
      videoUrl: String,
      caption: String
  ): Future[String] =
    post(
      s"${credentials.userId}/media",
      Map(
        "media_type" -> "REELS",
        "video_url" -> videoUrl,
        "caption" -> caption
      )
    ).map(json => (json \ "id").as[String])

  private def waitUntilFinished(
      containerId: String,
      checksLeft: Int
  ): Future[Unit] =
    get(containerId, "status_code,status").flatMap { json =>
      (json \ "status_code").as[String] match {
        case "FINISHED" => Future.unit
        case "ERROR" | "EXPIRED" =>
          Future.failed(
            new RuntimeException(s"Instagram container failed: $json")
          )
        case _ if checksLeft > 1 =>
          after(statusCheckInterval, actorSystem.scheduler)(Future.unit)
            .flatMap(_ => waitUntilFinished(containerId, checksLeft - 1))
        case _ =>
          Future.failed(
            new RuntimeException("Timed out waiting for Instagram container")
          )
      }
    }

  private def publish(containerId: String): Future[String] =
    post(
      s"${credentials.userId}/media_publish",
      Map("creation_id" -> containerId)
    ).map(json => (json \ "id").as[String])

  private def get(id: String, fields: String): Future[JsValue] =
    wsClient
      .url(s"$baseUrl/$id")
      .withQueryStringParameters(
        "fields" -> fields,
        "access_token" -> credentials.accessToken
      )
      .get()
      .map(checked)

  private def post(path: String, params: Map[String, String]): Future[JsValue] =
    wsClient
      .url(s"$baseUrl/$path")
      .post(params.updated("access_token", credentials.accessToken).map {
        case (k, v) => k -> Seq(v)
      })
      .map(checked)

  private def checked(response: play.api.libs.ws.WSResponse): JsValue =
    if (response.status >= 200 && response.status < 300) response.json
    else
      throw new RuntimeException(
        s"Instagram API returned ${response.status}: ${response.body}"
      )
}
