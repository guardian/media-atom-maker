package controllers

import com.gu.media.iconik.{
  IconikApiClient,
  IconikAssetResponse,
  IconikAssetVersion,
  IconikCollection,
  IconikCredentials,
  IconikFile,
  IconikRequestFailure
}
import org.mockito.MockitoSugar.{mock, when}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import play.api.libs.json.Json
import play.api.libs.ws.{WSClient, WSRequest, WSResponse}

import java.time.OffsetDateTime

import scala.concurrent.{Await, ExecutionContext, Future}
import scala.concurrent.duration._

class IconikApiClientTest extends AnyFlatSpec with Matchers {
  private implicit val executionContext: ExecutionContext =
    ExecutionContext.global

  "IconikApiClient" should "interpret successful, missing, and failed responses" in {
    val wsClient = mock[WSClient]
    val credentials = IconikCredentials("test-app", "test-token")
    val existingResponse = mock[WSResponse]
    val missingResponse = mock[WSResponse]
    val failedResponse = mock[WSResponse]

    def stubResponse(
        entityId: String,
        response: WSResponse,
        status: Int
    ): Unit = {
      val request = mock[WSRequest]
      when(
        wsClient.url(
          s"https://app.iconik.io/API/assets/v1/collections/$entityId/"
        )
      ).thenReturn(request)
      when(
        request.addHttpHeaders(
          "App-ID" -> credentials.appId,
          "Auth-Token" -> credentials.token,
          "Accept" -> "application/json"
        )
      ).thenReturn(request)
      when(request.get()).thenReturn(Future.successful(response))
      when(response.status).thenReturn(status)
    }

    stubResponse("existing", existingResponse, 200)
    stubResponse("missing", missingResponse, 404)
    stubResponse("failed", failedResponse, 500)
    when(existingResponse.json)
      .thenReturn(Json.obj("title" -> "Collection", "parent_id" -> "parent"))

    val client = new IconikApiClient(wsClient)

    Await.result(
      client.getCollection("existing", credentials),
      5.seconds
    ) shouldBe
      Right(Some(IconikCollection("Collection", Some("parent"))))
    Await.result(
      client.getCollection("missing", credentials),
      5.seconds
    ) shouldBe
      Right(None)
    Await.result(
      client.getCollection("failed", credentials),
      5.seconds
    ) shouldBe
      Left(
        IconikRequestFailure("Iconik returned HTTP 500 for collection failed")
      )
  }

  it should "fetch an asset by id from the assets list endpoint" in {
    val wsClient = mock[WSClient]
    val credentials = IconikCredentials("test-app", "test-token")
    val request = mock[WSRequest]
    val response = mock[WSResponse]
    when(wsClient.url("https://app.iconik.io/API/assets/v1/assets/"))
      .thenReturn(request)
    when(request.addQueryStringParameters("ids" -> "asset-1"))
      .thenReturn(request)
    when(
      request.addHttpHeaders(
        "App-ID" -> credentials.appId,
        "Auth-Token" -> credentials.token,
        "Accept" -> "application/json"
      )
    ).thenReturn(request)
    when(request.get()).thenReturn(Future.successful(response))
    when(response.status).thenReturn(200)
    when(response.json).thenReturn(
      Json.obj(
        "objects" -> Json.arr(
          Json.obj(
            "id" -> "asset-1",
            "title" -> "clip.mp4",
            "in_collections" -> Json.arr("c1", "c2"),
            "versions" -> Json.arr(
              Json.obj(
                "id" -> "version-1",
                "date_created" -> "2026-02-27T12:18:15.436000+00:00"
              )
            )
          )
        )
      )
    )

    val client = new IconikApiClient(wsClient)

    Await.result(client.getAsset("asset-1", credentials), 5.seconds) shouldBe
      Right(
        Some(
          IconikAssetResponse(
            "asset-1",
            "clip.mp4",
            List("c1", "c2"),
            versions = List(
              IconikAssetVersion(
                "version-1",
                OffsetDateTime.parse("2026-02-27T12:18:15.436000+00:00")
              )
            )
          )
        )
      )
  }

  it should "get the files of an asset version" in {
    val wsClient = mock[WSClient]
    val request = mock[WSRequest]
    val response = mock[WSResponse]
    val credentials = IconikCredentials("test-app", "test-token")

    when(
      wsClient.url(
        "https://app.iconik.io/API/files/v1/assets/asset-1/versions/version-1/files/"
      )
    ).thenReturn(request)
    when(
      request.addHttpHeaders(
        "App-ID" -> credentials.appId,
        "Auth-Token" -> credentials.token,
        "Accept" -> "application/json"
      )
    ).thenReturn(request)
    when(request.get()).thenReturn(Future.successful(response))
    when(response.status).thenReturn(200)
    when(response.json).thenReturn(
      Json.obj(
        "objects" -> Json.arr(
          Json.obj(
            "id" -> "file-1",
            "name" -> "clip.mp4",
            "size" -> 123,
            "status" -> "CLOSED",
            "date_created" -> "2026-03-06T15:19:32.897000+00:00"
          )
        )
      )
    )

    val client = new IconikApiClient(wsClient)

    Await.result(
      client.getVersionFiles("asset-1", "version-1", credentials),
      5.seconds
    ) shouldBe Right(
      List(
        IconikFile(
          "file-1",
          "clip.mp4",
          123,
          None,
          Some("CLOSED"),
          Some(OffsetDateTime.parse("2026-03-06T15:19:32.897000+00:00"))
        )
      )
    )
  }

  it should "get a file download URL from the files API" in {
    val wsClient = mock[WSClient]
    val request = mock[WSRequest]
    val response = mock[WSResponse]
    val credentials = IconikCredentials("test-app", "test-token")

    when(
      wsClient.url(
        "https://app.iconik.io/API/files/v1/assets/asset-1/files/file-1/download_url/"
      )
    ).thenReturn(request)
    when(
      request.addHttpHeaders(
        "App-ID" -> credentials.appId,
        "Auth-Token" -> credentials.token,
        "Accept" -> "application/json"
      )
    ).thenReturn(request)
    when(request.get()).thenReturn(Future.successful(response))
    when(response.status).thenReturn(200)
    when(response.json).thenReturn(Json.obj("url" -> "https://presigned.s3"))

    val client = new IconikApiClient(wsClient)

    Await.result(
      client.getFileDownloadUrl("asset-1", "file-1", credentials),
      5.seconds
    ) shouldBe Right("https://presigned.s3")
  }
}
