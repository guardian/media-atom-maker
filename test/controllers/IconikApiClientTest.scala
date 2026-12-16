package controllers

import com.gu.media.iconik.{
  IconikApiClient,
  IconikAsset,
  IconikCollection,
  IconikCredentials,
  IconikFile,
  IconikRequestFailure
}
import org.mockito.ArgumentMatchers.{any, eq => eqTo}
import org.mockito.MockitoSugar.{mock, when}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import play.api.libs.json.{JsObject, Json}
import play.api.libs.ws.{BodyWritable, WSClient, WSRequest, WSResponse}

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
            "external_id" -> "atom-1",
            "external_link" -> "https://mam.example.test/videos/atom-1",
            "in_collections" -> Json.arr("c1", "c2"),
            "files" -> Json.arr(
              Json.obj(
                "id" -> "file-1",
                "name" -> "clip.mp4",
                "size" -> 123,
                "directory_path" -> "Multimedia Production/Team",
                "status" -> "CLOSED"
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
          IconikAsset(
            "asset-1",
            "clip.mp4",
            files = List(
              IconikFile(
                "file-1",
                "clip.mp4",
                123,
                Some("Multimedia Production/Team"),
                Some("CLOSED")
              )
            ),
            externalId = Some("atom-1"),
            externalLink = Some("https://mam.example.test/videos/atom-1")
          )
        )
      )
  }

  it should "read the title from the asset's metadata view" in {
    val wsClient = mock[WSClient]
    val request = mock[WSRequest]
    val response = mock[WSResponse]
    val credentials = IconikCredentials("test-app", "test-token")
    when(
      wsClient.url(
        "https://app.iconik.io/API/metadata/v1/assets/asset%2F1/views/77db75ac-d2ba-11f1-95c1-aa6731a83c5b/"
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
    val client = new IconikApiClient(wsClient)

    def getTitle =
      Await.result(client.getMetadataTitle("asset/1", credentials), 5.seconds)

    when(response.json).thenReturn(
      Json.obj(
        "metadata_values" -> Json.obj(
          "zype_title" -> Json.obj(
            "date_created" -> "2026-12-16T15:56:10.522000+00:00",
            "field_values" -> Json.arr(Json.obj("value" -> "Changing a title"))
          )
        )
      )
    )
    getTitle shouldBe Right(Some("Changing a title"))

    when(response.json).thenReturn(Json.obj("metadata_values" -> Json.obj()))
    getTitle shouldBe Right(None)
    when(response.json).thenReturn(
      Json.obj(
        "metadata_values" -> Json.obj(
          "zype_title" -> Json.obj("field_values" -> Json.arr())
        )
      )
    )
    getTitle shouldBe Right(None)
    when(response.json).thenReturn(
      Json.obj(
        "metadata_values" -> Json.obj(
          "zype_title" -> Json.obj(
            "field_values" -> Json.arr(Json.obj("value" -> "  "))
          )
        )
      )
    )
    getTitle shouldBe Right(None)
    when(response.json).thenReturn(
      Json.obj(
        "metadata_values" -> Json.obj(
          "zype_title" -> Json.obj(
            "field_values" -> Json.arr(Json.obj("value" -> 123))
          )
        )
      )
    )
    getTitle shouldBe Left(
      IconikRequestFailure("Iconik returned invalid metadata for asset asset/1")
    )
    when(response.status).thenReturn(503)
    getTitle shouldBe Left(
      IconikRequestFailure(
        "Iconik returned HTTP 503 for metadata of asset asset/1"
      )
    )
  }

  it should "set an asset's external reference with a PATCH" in {
    val wsClient = mock[WSClient]
    val request = mock[WSRequest]
    val response = mock[WSResponse]
    val credentials = IconikCredentials("test-app", "test-token")
    val body = Json.obj(
      "external_id" -> "atom-1",
      "external_link" -> "https://mam.example.test/videos/atom-1"
    )

    when(wsClient.url("https://app.iconik.io/API/assets/v1/assets/asset-1/"))
      .thenReturn(request)
    when(
      request.addHttpHeaders(
        "App-ID" -> credentials.appId,
        "Auth-Token" -> credentials.token,
        "Accept" -> "application/json"
      )
    ).thenReturn(request)
    when(request.patch(eqTo(body))(any[BodyWritable[JsObject]]))
      .thenReturn(Future.successful(response))
    when(response.status).thenReturn(200)

    val client = new IconikApiClient(wsClient)

    Await.result(
      client.setExternalReference(
        "asset-1",
        "atom-1",
        "https://mam.example.test/videos/atom-1",
        credentials
      ),
      5.seconds
    ) shouldBe Right(())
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

  it should "get a file from the Files API" in {
    val wsClient = mock[WSClient]
    val credentials = IconikCredentials("test-app", "test-token")

    def stubFile(fileId: String, status: Int): WSResponse = {
      val request = mock[WSRequest]
      val response = mock[WSResponse]
      when(
        wsClient.url(
          s"https://app.iconik.io/API/files/v1/assets/asset-1/files/$fileId/"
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
      response
    }

    when(stubFile("file-1", 200).json).thenReturn(
      Json.obj(
        "id" -> "file-1",
        "name" -> "clip.mp4",
        "size" -> 1024,
        "status" -> "CLOSED"
      )
    )
    stubFile("missing", 404)
    stubFile("failed", 500)

    val client = new IconikApiClient(wsClient)
    def get(fileId: String) =
      Await.result(client.getFile("asset-1", fileId, credentials), 5.seconds)

    get("file-1") shouldBe Right(
      Some(IconikFile("file-1", "clip.mp4", 1024L, None, Some("CLOSED")))
    )
    get("missing") shouldBe Right(None)
    get("failed").isLeft shouldBe true
  }
}
