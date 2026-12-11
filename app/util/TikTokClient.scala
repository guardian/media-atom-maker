package util

import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.pattern.after
import play.api.libs.json.{JsValue, Json}
import play.api.libs.ws.{WSClient, WSResponse}

import scala.concurrent.duration._
import scala.concurrent.{ExecutionContext, Future}

case class TikTokCredentials(accessToken: String)

class TikTokClient(
    wsClient: WSClient,
    credentials: TikTokCredentials,
    actorSystem: ActorSystem
)(implicit ec: ExecutionContext) {
  private val baseUrl = "https://open.tiktokapis.com/v2/post/publish"
  private val maxStatusChecks = 60
  private val statusCheckInterval = 5.seconds

  // TikTok requires videos larger than 64MB to be uploaded in several chunks,
  // which isn't supported here.
  private val maxVideoBytes = 64 * 1024 * 1024

  // Clients that TikTok hasn't audited can only post privately, to accounts
  // that are themselves private.
  private val privacyLevel = "SELF_ONLY"

  // The video is uploaded to TikTok rather than pulled from a URL, because
  // pulling needs the URL's domain to be verified with TikTok.
  def postVideo(videoUrl: String, caption: String): Future[Unit] =
    for {
      video <- download(videoUrl)
      _ <- checkPrivacyLevelAllowed()
      init <- initialise(caption, video.length)
      _ <- upload((init \ "data" \ "upload_url").as[String], video)
      _ <- waitUntilPublished((init \ "data" \ "publish_id").as[String])
    } yield ()

  private def download(videoUrl: String): Future[Array[Byte]] =
    wsClient.url(videoUrl).get().map { response =>
      val bytes = response.bodyAsBytes.toArray
      if (response.status != 200)
        throw new RuntimeException(
          s"Could not download the video: ${response.status}"
        )
      if (bytes.length > maxVideoBytes)
        throw new RuntimeException("The video is larger than 64MB")
      bytes
    }

  private def checkPrivacyLevelAllowed(): Future[Unit] =
    post("creator_info/query/", Json.obj()).map { json =>
      val options = (json \ "data" \ "privacy_level_options").as[Seq[String]]
      if (!options.contains(privacyLevel))
        throw new RuntimeException(
          s"TikTok doesn't allow $privacyLevel for this account: $options"
        )
    }

  private def initialise(caption: String, size: Int): Future[JsValue] =
    post(
      "video/init/",
      Json.obj(
        "post_info" -> Json.obj(
          "title" -> caption,
          "privacy_level" -> privacyLevel
        ),
        "source_info" -> Json.obj(
          "source" -> "FILE_UPLOAD",
          "video_size" -> size,
          "chunk_size" -> size,
          "total_chunk_count" -> 1
        )
      )
    )

  private def upload(uploadUrl: String, video: Array[Byte]): Future[Unit] =
    wsClient
      .url(uploadUrl)
      .addHttpHeaders(
        "Content-Type" -> "video/mp4",
        "Content-Range" -> s"bytes 0-${video.length - 1}/${video.length}"
      )
      .put(video)
      .map { response =>
        if (response.status != 201)
          throw new RuntimeException(
            s"TikTok upload returned ${response.status}: ${response.body}"
          )
      }

  private def waitUntilPublished(
      publishId: String,
      checksLeft: Int = maxStatusChecks
  ): Future[Unit] =
    post("status/fetch/", Json.obj("publish_id" -> publishId)).flatMap { json =>
      (json \ "data" \ "status").as[String] match {
        case "PUBLISH_COMPLETE" => Future.unit
        case "FAILED" =>
          Future.failed(
            new RuntimeException(
              s"TikTok failed to publish the video: ${(json \ "data" \ "fail_reason").asOpt[String]}"
            )
          )
        case _ if checksLeft > 1 =>
          after(statusCheckInterval, actorSystem.scheduler)(Future.unit)
            .flatMap(_ => waitUntilPublished(publishId, checksLeft - 1))
        case _ =>
          Future.failed(
            new RuntimeException("Timed out waiting for TikTok to publish")
          )
      }
    }

  private def post(path: String, body: JsValue): Future[JsValue] =
    wsClient
      .url(s"$baseUrl/$path")
      .addHttpHeaders("Authorization" -> s"Bearer ${credentials.accessToken}")
      .post(body)
      .map(checked)

  // TikTok reports most failures in the body of the response.
  private def checked(response: WSResponse): JsValue = {
    val code = (response.json \ "error" \ "code").asOpt[String]
    if (response.status >= 200 && response.status < 300 && code.contains("ok"))
      response.json
    else
      throw new RuntimeException(
        s"TikTok API returned ${response.status}: ${response.body}"
      )
  }
}
