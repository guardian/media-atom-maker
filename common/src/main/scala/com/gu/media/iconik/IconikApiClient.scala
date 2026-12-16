package com.gu.media.iconik

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import play.api.http.Status.{NOT_FOUND, OK}
import play.api.libs.json.{JsObject, JsResult, JsSuccess, JsValue, Json}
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

  def getMetadataTitle(
      assetId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Option[String]]]

  /** Records the atom on the Iconik asset so editors can navigate to it */
  def setExternalReference(
      assetId: String,
      externalId: String,
      externalLink: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Unit]]
}

trait IconikFileClient {

  /** The file's current state from the Files API, which is up to date as soon
    * as the file webhook fires, unlike the asset's list of files
    */
  def getFile(
      assetId: String,
      fileId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Option[IconikFile]]]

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
  private val metadataViewId = "77db75ac-d2ba-11f1-95c1-aa6731a83c5b"

  override def getMetadataTitle(
      assetId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Option[String]]] = {
    val encodedAssetId = URLEncoder.encode(assetId, UTF_8).replace("+", "%20")
    wsClient
      .url(
        s"$baseUrl/API/metadata/v1/assets/$encodedAssetId/views/$metadataViewId/"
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
            val title: JsResult[Option[String]] =
              (response.json \ "metadata_values")
                .validate[JsObject]
                .flatMap { values =>
                  (values \ "zype_title").validateOpt[JsObject].flatMap {
                    case None => JsSuccess(None)
                    case Some(field) =>
                      (field \ "field_values")
                        .validateOpt[List[JsObject]]
                        .flatMap {
                          _.flatMap(_.headOption) match {
                            case None => JsSuccess(None)
                            case Some(value) =>
                              (value \ "value")
                                .validateOpt[String]
                                .map(_.filter(_.trim.nonEmpty))
                          }
                        }
                  }
                }
            title.asEither.left.map(_ =>
              IconikRequestFailure(
                s"Iconik returned invalid metadata for asset $assetId"
              )
            )
          case status =>
            Left(
              IconikRequestFailure(
                s"Iconik returned HTTP $status for metadata of asset $assetId"
              )
            )
        }
      }
      .recover { case NonFatal(error) =>
        Left(
          IconikRequestFailure(
            s"Failed to request metadata for Iconik asset $assetId",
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

  override def getFile(
      assetId: String,
      fileId: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Option[IconikFile]]] = {
    val encodedAssetId = URLEncoder.encode(assetId, UTF_8).replace("+", "%20")
    val encodedFileId = URLEncoder.encode(fileId, UTF_8).replace("+", "%20")
    wsClient
      .url(
        s"$baseUrl/API/files/v1/assets/$encodedAssetId/files/$encodedFileId/"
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
            response.json
              .validate[IconikFile]
              .asEither
              .map(Some(_))
              .left
              .map(_ =>
                IconikRequestFailure(
                  s"Iconik returned an invalid response for file $fileId of asset $assetId"
                )
              )
          case NOT_FOUND => Right(None)
          case status =>
            Left(
              IconikRequestFailure(
                s"Iconik returned HTTP $status for file $fileId of asset $assetId"
              )
            )
        }
      }
      .recover { case NonFatal(error) =>
        Left(
          IconikRequestFailure(
            s"Failed to request file $fileId of asset $assetId",
            Some(error)
          )
        )
      }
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

  override def setExternalReference(
      assetId: String,
      externalId: String,
      externalLink: String,
      credentials: IconikCredentials
  ): Future[Either[IconikRequestFailure, Unit]] = {
    val encodedAssetId = URLEncoder.encode(assetId, UTF_8).replace("+", "%20")
    wsClient
      .url(s"$baseUrl/API/assets/v1/assets/$encodedAssetId/")
      .addHttpHeaders(
        "App-ID" -> credentials.appId,
        "Auth-Token" -> credentials.token,
        "Accept" -> "application/json"
      )
      .patch(
        Json.obj("external_id" -> externalId, "external_link" -> externalLink)
      )
      .map { response =>
        if (response.status >= 200 && response.status < 300) Right(())
        else
          Left(
            IconikRequestFailure(
              s"Iconik returned HTTP ${response.status} when setting the external reference of asset $assetId"
            )
          )
      }
      .recover { case NonFatal(error) =>
        Left(
          IconikRequestFailure(
            s"Failed to set the external reference of Iconik asset $assetId",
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
}
