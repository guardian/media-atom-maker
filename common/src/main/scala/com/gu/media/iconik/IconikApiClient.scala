package com.gu.media.iconik

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import play.api.http.Status.{NOT_FOUND, OK}
import play.api.libs.json.Json
import play.api.libs.ws.WSClient

import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

trait IconikCollectionClient {
  def getCollection(
      entityId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Option[IconikCollection]]]
}

trait IconikAssetClient {
  def getAsset(
      assetId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Option[IconikAsset]]]

  def setAssetAtomUrl(
      assetId: String,
      atomUrl: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Unit]]
}

trait IconikFileClient {
  def getFileDownloadUrl(
      assetId: String,
      fileId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, String]]
}

trait IconikPublicationClient {
  def getPublications(
      assetId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, List[IconikPublication]]]
}
class IconikApiClient(
    wsClient: WSClient,
    baseUrl: String = "https://app.iconik.io"
)(implicit executionContext: ExecutionContext)
    extends IconikCollectionClient
    with IconikAssetClient
    with IconikFileClient
    with IconikPublicationClient {
  private val atomUrlMetadataViewId = "77db75ac-d2ba-11f1-95c1-aa6731a83c5b"

  // Lives in the separate Iconik Files API. The response is a file object whose
  // `url` is a pre-signed S3 URL.
  override def getFileDownloadUrl(
      assetId: String,
      fileId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, String]] = {
    val encodedAssetId = URLEncoder.encode(assetId, UTF_8).replace("+", "%20")
    val encodedFileId = URLEncoder.encode(fileId, UTF_8).replace("+", "%20")
    wsClient
      .url(
        s"$baseUrl/API/files/v1/assets/$encodedAssetId/files/$encodedFileId/download_url/"
      )
      .addHttpHeaders(
        "App-ID" -> credentials.appId,
        "Auth-Token" -> credentials.token,
        "Accept" -> "application/json"
      )
      .get()
      .map { response =>
        response.status match {
          case OK =>
            (response.json \ "url")
              .validate[String]
              .asEither
              .left
              .map(_ =>
                IconikRequestFailure(
                  s"Iconik returned no download URL for file $fileId of asset $assetId"
                )
              )
          case status =>
            Left(
              IconikRequestFailure(
                s"Iconik returned HTTP $status for the download URL of file $fileId of asset $assetId"
              )
            )
        }
      }
      .recover { case NonFatal(error) =>
        Left(
          IconikRequestFailure(
            s"Failed to request download URL for file $fileId of asset $assetId",
            Some(error)
          )
        )
      }
  }

  override def getAsset(
      assetId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Option[IconikAsset]]] =
    wsClient
      .url(s"$baseUrl/API/assets/v1/assets/")
      .addQueryStringParameters("ids" -> assetId)
      .addHttpHeaders(
        "App-ID" -> credentials.appId,
        "Auth-Token" -> credentials.token,
        "Accept" -> "application/json"
      )
      .get()
      .map { response =>
        response.status match {
          case OK =>
            (response.json \ "objects")
              .validate[List[IconikAsset]]
              .asEither
              .left
              .map(_ =>
                IconikRequestFailure(
                  s"Iconik returned an invalid response for asset $assetId"
                )
              )
              .map(_.find(_.id == assetId))
          case NOT_FOUND => Right(None)
          case status =>
            Left(
              IconikRequestFailure(
                s"Iconik returned HTTP $status for asset $assetId"
              )
            )
        }
      }
      .recover { case NonFatal(error) =>
        Left(
          IconikRequestFailure(
            s"Failed to request Iconik asset $assetId",
            Some(error)
          )
        )
      }

  override def setAssetAtomUrl(
      assetId: String,
      atomUrl: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Unit]] = {
    val encodedAssetId = URLEncoder.encode(assetId, UTF_8).replace("+", "%20")
    val metadataValues = Json.obj(
      "metadata_values" -> Json.obj(
        "AtomUrl" -> Json.obj(
          "field_values" -> Json.arr(
            Json.obj("label" -> "Atom", "value" -> atomUrl)
          ),
          "mode" -> "overwrite"
        )
      )
    )

    wsClient
      .url(
        s"$baseUrl/API/metadata/v1/assets/$encodedAssetId/views/$atomUrlMetadataViewId/"
      )
      .addQueryStringParameters("ignore_unchanged" -> "true")
      .addHttpHeaders(
        "App-ID" -> credentials.appId,
        "Auth-Token" -> credentials.token,
        "Accept" -> "application/json"
      )
      .put(metadataValues)
      .map { response =>
        if (response.status >= 200 && response.status < 300) Right(())
        else
          Left(
            IconikRequestFailure(
              s"Iconik returned HTTP ${response.status} when setting the Atom URL metadata of asset $assetId"
            )
          )
      }
      .recover { case NonFatal(error) =>
        Left(
          IconikRequestFailure(
            s"Failed to set the Atom URL metadata of Iconik asset $assetId",
            Some(error)
          )
        )
      }
  }

  override def getCollection(
      entityId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Option[IconikCollection]]] = {
    val encodedId = URLEncoder.encode(entityId, UTF_8).replace("+", "%20")
    wsClient
      .url(s"$baseUrl/API/assets/v1/collections/$encodedId/")
      .addHttpHeaders(
        "App-ID" -> credentials.appId,
        "Auth-Token" -> credentials.token,
        "Accept" -> "application/json"
      )
      .get()
      .map { response =>
        response.status match {
          case NOT_FOUND => Right(None)
          case OK =>
            response.json
              .validate[IconikCollection]
              .asEither
              .left
              .map(_ =>
                IconikRequestFailure(
                  s"Iconik returned an invalid collection for $entityId"
                )
              )
              .map(Some(_))
          case status =>
            Left(
              IconikRequestFailure(
                s"Iconik returned HTTP $status for collection $entityId"
              )
            )
        }
      }
      .recover { case NonFatal(error) =>
        Left(
          IconikRequestFailure(
            s"Failed to request Iconik collection $entityId",
            Some(error)
          )
        )
      }
  }

  // Publications unfortunatley need to be found through the search API, where
  // objects are of type `POST` whose `original_asset_id` is the published asset.
  // The page length is hardcoded to 100, as we'll unlikely have more than a handful
  // of publications per asset.
  override def getPublications(
      assetId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, List[IconikPublication]]] =
    wsClient
      .url(s"$baseUrl/API/search/v1/search/")
      .addQueryStringParameters(
        "generate_signed_url" -> "false",
        "save_search_history" -> "false",
        "types" -> "POST",
        "per_page" -> "100"
      )
      .addHttpHeaders(
        "App-ID" -> credentials.appId,
        "Auth-Token" -> credentials.token,
        "Accept" -> "application/json"
      )
      .post(
        Json.obj(
          "doc_types" -> Json.arr("assets"),
          "sort" -> Json.arr(
            Json.obj("name" -> "date_created", "order" -> "desc")
          ),
          "filter" -> Json.obj(
            "operator" -> "AND",
            "terms" -> Json.arr(
              Json.obj("name" -> "status", "value_in" -> Json.arr("ACTIVE")),
              Json.obj(
                "name" -> "original_asset_id",
                "value_in" -> Json.arr(assetId)
              )
            ),
            "filters" -> Json.arr(
              Json.obj(
                "operator" -> "AND",
                "terms" -> Json.arr(
                  Json.obj(
                    "name" -> "publication_status",
                    "value_in" -> Json.arr("PUBLISHED")
                  )
                )
              )
            )
          )
        )
      )
      .map { response =>
        response.status match {
          case OK =>
            (response.json \ "objects")
              .validate[List[IconikPublication]]
              .asEither
              .left
              .map(_ =>
                IconikRequestFailure(
                  s"Iconik returned an invalid publications response for asset $assetId"
                )
              )
          case status =>
            Left(
              IconikRequestFailure(
                s"Iconik returned HTTP $status for publications of asset $assetId"
              )
            )
        }
      }
      .recover { case NonFatal(error) =>
        Left(
          IconikRequestFailure(
            s"Failed to request publications of Iconik asset $assetId",
            Some(error)
          )
        )
      }
}
