package controllers

import com.gu.media.iconik.{
  IconikApiClient,
  IconikAsset,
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
            "metadata" -> Json.obj(
              "zype_title" -> Json.arr("Zype title")
            ),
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
            metadata = Map(
              "zype_title" -> List("Zype title")
            ),
            files = List(
              IconikFile(
                "file-1",
                "clip.mp4",
                123,
                Some("Multimedia Production/Team"),
                Some("CLOSED")
              )
            )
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

  it should "write the Atom URL metadata value to the asset view" in {
    val wsClient = mock[WSClient]
    val request = mock[WSRequest]
    val response = mock[WSResponse]
    val credentials = IconikCredentials("test-app", "test-token")
    val expectedBody = Json.obj(
      "metadata_values" -> Json.obj(
        "AtomUrl" -> Json.obj(
          "field_values" -> Json.arr(
            Json.obj(
              "label" -> "Atom",
              "value" -> "https://mam.example.test/videos/atom-1"
            )
          ),
          "mode" -> "overwrite"
        )
      )
    )

    when(
      wsClient.url(
        "https://app.iconik.io/API/metadata/v1/assets/asset-1/views/77db75ac-d2ba-11f1-95c1-aa6731a83c5b/"
      )
    ).thenReturn(request)
    when(request.addQueryStringParameters("ignore_unchanged" -> "true"))
      .thenReturn(request)
    when(
      request.addHttpHeaders(
        "App-ID" -> credentials.appId,
        "Auth-Token" -> credentials.token,
        "Accept" -> "application/json"
      )
    ).thenReturn(request)
    when(request.put(expectedBody)).thenReturn(Future.successful(response))
    when(response.status).thenReturn(200)

    val client = new IconikApiClient(wsClient)

    Await.result(
      client.setAssetAtomUrl(
        "asset-1",
        "https://mam.example.test/videos/atom-1",
        credentials
      ),
      5.seconds
    ) shouldBe Right(())
  }

  it should "return a failure when Iconik rejects an Atom URL metadata update" in {
    val wsClient = mock[WSClient]
    val request = mock[WSRequest]
    val response = mock[WSResponse]
    val credentials = IconikCredentials("test-app", "test-token")
    val expectedBody = Json.obj(
      "metadata_values" -> Json.obj(
        "AtomUrl" -> Json.obj(
          "field_values" -> Json.arr(
            Json.obj(
              "label" -> "Atom",
              "value" -> "https://mam.example.test/videos/atom-1"
            )
          ),
          "mode" -> "overwrite"
        )
      )
    )

    when(
      wsClient.url(
        "https://app.iconik.io/API/metadata/v1/assets/asset-1/views/77db75ac-d2ba-11f1-95c1-aa6731a83c5b/"
      )
    ).thenReturn(request)
    when(request.addQueryStringParameters("ignore_unchanged" -> "true"))
      .thenReturn(request)
    when(
      request.addHttpHeaders(
        "App-ID" -> credentials.appId,
        "Auth-Token" -> credentials.token,
        "Accept" -> "application/json"
      )
    ).thenReturn(request)
    when(request.put(expectedBody)).thenReturn(Future.successful(response))
    when(response.status).thenReturn(403)

    val client = new IconikApiClient(wsClient)

    Await.result(
      client.setAssetAtomUrl(
        "asset-1",
        "https://mam.example.test/videos/atom-1",
        credentials
      ),
      5.seconds
    ) shouldBe Left(
      IconikRequestFailure(
        "Iconik returned HTTP 403 when setting the Atom URL metadata of asset asset-1"
      )
    )
  }
}
