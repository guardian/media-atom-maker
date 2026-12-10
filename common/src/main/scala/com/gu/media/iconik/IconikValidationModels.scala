package com.gu.media.iconik

import play.api.libs.json._

import scala.util.{Failure, Success, Try}

case class IconikCredentials(appId: String, token: String)

object IconikCredentials {
  def fromSecret(secret: String): IconikCredentials = {
    if (secret == null || secret.isEmpty)
      throw new IllegalStateException("Iconik credentials secret is empty")

    val credentials = Try(Json.parse(secret)) match {
      case Success(value) => value
      case Failure(error) =>
        throw new IllegalStateException(
          "Iconik credentials secret is not valid JSON",
          error
        )
    }
    credentials match {
      case json: JsObject =>
        IconikCredentials(
          requiredCredential(json, "app-id"),
          requiredCredential(json, "token")
        )
      case _ =>
        throw new IllegalStateException(
          "Iconik credentials secret must be a JSON object"
        )
    }
  }

  private def requiredCredential(
      credentials: JsObject,
      name: String
  ): String =
    (credentials \ name)
      .asOpt[String]
      .filter(_.nonEmpty)
      .getOrElse(
        throw new IllegalStateException(
          s"Iconik credentials secret is missing $name"
        )
      )
}

case class IconikEntity(
    entityType: String,
    id: String,
    name: String,
    parentId: Option[String]
)

case class IconikCollection(title: String, parentId: Option[String])

object IconikCollection {
  implicit val reads: Reads[IconikCollection] = Reads { json =>
    for {
      title <- (json \ "title").validate[String]
      parentId <- (json \ "parent_id").validateOpt[String]
    } yield IconikCollection(title, parentId)
  }
}

case class IconikFile(
    id: String,
    name: String,
    size: Long,
    directoryPath: Option[String],
    status: Option[String]
)

object IconikFile {
  implicit val reads: Reads[IconikFile] = Reads { json =>
    for {
      id <- (json \ "id").validate[String]
      name <- (json \ "name").validate[String]
      size <- (json \ "size").validate[Long]
      directoryPath <- (json \ "directory_path").validateOpt[String]
      status <- (json \ "status").validateOpt[String]
    } yield IconikFile(id, name, size, directoryPath, status)
  }

  // TODO: Yet to determine which file is the active one to upload
  def selectSourceFile(files: List[IconikFile]): Option[IconikFile] =
    files.find(_.status.contains("CLOSED"))
}

// A post of an asset to an off-platform destination, e.g. TikTok
case class IconikPublication(
    id: String,
    destinationType: Option[String],
    destinationName: Option[String],
    publishedAt: Option[String],
    status: Option[String]
)

object IconikPublication {
  implicit val reads: Reads[IconikPublication] = Reads { json =>
    for {
      id <- (json \ "id").validate[String]
      destinationType <- (json \ "destination_type").validateOpt[String]
      destinationName <- (json \ "destination_name").validateOpt[String]
      publishedAt <- (json \ "date_published_at").validateOpt[String]
      status <- (json \ "publication_status").validateOpt[String]
    } yield IconikPublication(
      id,
      destinationType,
      destinationName,
      publishedAt,
      status
    )
  }

  implicit val writes: OWrites[IconikPublication] = Json.writes
}

case class IconikAsset(
    id: String,
    title: String,
    files: List[IconikFile] = Nil,
    externalId: Option[String] = None,
    externalLink: Option[String] = None,
    durationMillis: Option[Long] = None,
    zypeTitle: Option[String] = None
) {

  /** The editorial title if one has been entered, otherwise the asset title,
    * which is usually the filename
    */
  def atomTitle: String = zypeTitle.filter(_.trim.nonEmpty).getOrElse(title)
}

object IconikAsset {
  // Metadata values are lists, e.g. "zype_title": ["My title"]
  private def firstString(values: Option[List[JsValue]]): Option[String] =
    values.getOrElse(Nil).collectFirst { case JsString(value) => value }

  implicit val reads: Reads[IconikAsset] = Reads { json =>
    for {
      id <- (json \ "id").validate[String]
      title <- (json \ "title").validate[String]
      files <- (json \ "files")
        .validateOpt[List[IconikFile]]
        .map(_.getOrElse(Nil))
      externalId <- (json \ "external_id").validateOpt[String]
      externalLink <- (json \ "external_link").validateOpt[String]
      durationMillis <- (json \ "duration_milliseconds").validateOpt[Long]
      zypeTitle <- (json \ "metadata" \ "zype_title")
        .validateOpt[List[JsValue]]
        .map(firstString)
    } yield IconikAsset(
      id,
      title,
      files,
      externalId,
      externalLink,
      durationMillis,
      zypeTitle
    )
  }
}

case class IconikEntityValidationResult(
    entityType: String,
    id: String,
    exists: Boolean,
    nameMatches: Option[Boolean],
    parentMatches: Option[Boolean],
    expectedName: String,
    iconikName: Option[String],
    expectedParentId: Option[String],
    iconikParentId: Option[String]
) {
  def toJson: JsObject = Json.obj(
    "entityType" -> entityType,
    "id" -> id,
    "exists" -> exists,
    "nameMatches" -> optionalBoolean(nameMatches),
    "parentMatches" -> optionalBoolean(parentMatches),
    "expectedName" -> expectedName,
    "iconikName" -> optionalString(iconikName),
    "expectedParentId" -> optionalString(expectedParentId),
    "iconikParentId" -> optionalString(iconikParentId)
  )

  private def optionalBoolean(value: Option[Boolean]): JsValue =
    value.map(JsBoolean(_)).getOrElse(JsNull)

  private def optionalString(value: Option[String]): JsValue =
    value.map(JsString(_)).getOrElse(JsNull)
}

case class IconikValidationSummary(
    total: Int,
    missing: Int,
    nameMismatches: Int,
    parentMismatches: Int
) {
  def toJson: JsObject = Json.obj(
    "total" -> total,
    "missing" -> missing,
    "nameMismatches" -> nameMismatches,
    "parentMismatches" -> parentMismatches
  )
}

case class IconikValidationReport(
    entities: List[IconikEntityValidationResult],
    summary: IconikValidationSummary
) {
  def toJson: JsObject =
    Json.obj(
      "entities" -> JsArray(entities.map(_.toJson)),
      "summary" -> summary.toJson
    )
}

object IconikValidationReport {
  def fromEntities(
      entities: List[IconikEntityValidationResult]
  ): IconikValidationReport =
    IconikValidationReport(
      entities,
      IconikValidationSummary(
        total = entities.size,
        missing = entities.count(entity => !entity.exists),
        nameMismatches = entities.count(_.nameMatches.contains(false)),
        parentMismatches = entities.count(_.parentMatches.contains(false))
      )
    )
}

sealed trait IconikValidationError {
  def message: String
  def cause: Option[Throwable]
}

case class DynamoFailure(
    message: String,
    cause: Option[Throwable] = None
) extends IconikValidationError

case class IconikRequestFailure(
    message: String,
    cause: Option[Throwable] = None
) extends IconikValidationError
