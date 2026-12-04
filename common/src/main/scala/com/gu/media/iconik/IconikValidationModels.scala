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

// `projectName` is the `ProjectName` metadata field, which only Iconik project
// collections have (commissions and working groups don't)
case class IconikCollection(
    title: String,
    parentId: Option[String],
    projectName: Option[String] = None,
    parents: List[String] = Nil
)

object IconikCollection {
  implicit val reads: Reads[IconikCollection] = Reads { json =>
    for {
      title <- (json \ "title").validate[String]
      parentId <- (json \ "parent_id").validateOpt[String]
      parents <- (json \ "parents")
        .validateOpt[List[String]]
        .map(_.getOrElse(Nil))
    } yield IconikCollection(
      title,
      parentId,
      (json \ "metadata" \ "ProjectName" \ 0).asOpt[String],
      parents
    )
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

  // Iconik keeps copies of a file in the archive tree as well as the
  // production tree; only the production copy should be used.
  val productionDirectoryPrefix = "Multimedia Production"

  def selectSourceFile(files: List[IconikFile]): Option[IconikFile] =
    files.find(file =>
      file.status.contains("CLOSED") &&
        file.directoryPath.exists(_.startsWith(productionDirectoryPrefix))
    )
}

case class IconikAssetResponse(
    id: String,
    title: String,
    inCollections: List[String],
    files: List[IconikFile] = Nil
)

object IconikAssetResponse {
  implicit val reads: Reads[IconikAssetResponse] = Reads { json =>
    for {
      id <- (json \ "id").validate[String]
      title <- (json \ "title").validate[String]
      inCollections <- (json \ "in_collections")
        .validateOpt[List[String]]
        .map(_.getOrElse(Nil))
      files <- (json \ "files")
        .validateOpt[List[IconikFile]]
        .map(_.getOrElse(Nil))
    } yield IconikAssetResponse(id, title, inCollections, files)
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
