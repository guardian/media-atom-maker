package com.gu.media.iconik

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import play.api.http.Status.{NOT_FOUND, OK}
import play.api.libs.json.{JsSuccess, JsValue}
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

class IconikApiClient(
    wsClient: WSClient,
    baseUrl: String = "https://app.iconik.io"
)(implicit executionContext: ExecutionContext)
    extends IconikCollectionClient
    with IconikAssetClient {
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
