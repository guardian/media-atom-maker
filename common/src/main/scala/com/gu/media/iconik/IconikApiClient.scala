package com.gu.media.iconik

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import play.api.http.Status.{NOT_FOUND, OK}
import play.api.libs.json.{JsSuccess, JsValue, Json}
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
  ): Future[Either[IconikRequestFailure, Option[IconikAssetResponse]]]
}

trait IconikFileClient {
  def getVersionFiles(
      assetId: String,
      versionId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, List[IconikFile]]]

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
  override def getVersionFiles(
      assetId: String,
      versionId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, List[IconikFile]]] = {
    val encodedAssetId = URLEncoder.encode(assetId, UTF_8).replace("+", "%20")
    val encodedVersionId =
      URLEncoder.encode(versionId, UTF_8).replace("+", "%20")
    wsClient
      .url(
        s"$baseUrl/API/files/v1/assets/$encodedAssetId/versions/$encodedVersionId/files/"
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
            (response.json \ "objects")
              .validate[List[JsValue]]
              .asEither
              .left
              .map(_ =>
                IconikRequestFailure(
                  s"Iconik returned an invalid files response for version $versionId of asset $assetId"
                )
              )
              .map(_.flatMap(_.asOpt[IconikFile]))
          case status =>
            Left(
              IconikRequestFailure(
                s"Iconik returned HTTP $status for the files of version $versionId of asset $assetId"
              )
            )
        }
      }
      .recover { case NonFatal(error) =>
        Left(
          IconikRequestFailure(
            s"Failed to request files for version $versionId of asset $assetId",
            Some(error)
          )
        )
      }
  }

  // Publications are assets of type `post` whose `original_asset_id` is the
  // published asset, so they are found through the search API. Only the first
  // page of results is read.
  override def getPublications(
      assetId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, List[IconikPublication]]] =
    wsClient
      .url(s"$baseUrl/API/search/v1/search/")
      .addQueryStringParameters(
        "generate_signed_url" -> "false",
        "save_search_history" -> "false",
        "types" -> "POST"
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

  // Uses the list endpoint rather than the single asset endpoint because it
  // returns more data (e.g. all files and their storage locations)
  override def getAsset(
      assetId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Option[IconikAssetResponse]]] =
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
              .validate[List[JsValue]]
              .flatMap(objects =>
                objects
                  .find(obj => (obj \ "id").asOpt[String].contains(assetId))
                  .map(_.validate[IconikAssetResponse].map(Some(_)))
                  .getOrElse(JsSuccess(None))
              )
              .asEither
              .left
              .map(_ =>
                IconikRequestFailure(
                  s"Iconik returned an invalid asset response for $assetId"
                )
              )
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
}
