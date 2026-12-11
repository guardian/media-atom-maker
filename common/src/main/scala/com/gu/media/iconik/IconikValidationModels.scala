package com.gu.media.iconik

import play.api.libs.json._

import java.time.OffsetDateTime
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
    status: Option[String],
    dateCreated: Option[OffsetDateTime] = None
)

object IconikFile {
  implicit val reads: Reads[IconikFile] = Reads { json =>
    for {
      id <- (json \ "id").validate[String]
      name <- (json \ "name").validate[String]
      size <- (json \ "size").validate[Long]
      directoryPath <- (json \ "directory_path").validateOpt[String]
      status <- (json \ "status").validateOpt[String]
      dateCreated = (json \ "date_created")
        .asOpt[String]
        .flatMap(value => Try(OffsetDateTime.parse(value)).toOption)
    } yield IconikFile(id, name, size, directoryPath, status, dateCreated)
  }

  // The latest closed file of a version
  def selectSourceFile(files: List[IconikFile]): Option[IconikFile] =
    files
      .filter(_.status.contains("CLOSED"))
      .maxByOption(_.dateCreated.fold(Long.MinValue)(_.toInstant.toEpochMilli))
}

case class IconikAssetVersion(id: String, dateCreated: OffsetDateTime)

object IconikAssetVersion {
  implicit val reads: Reads[IconikAssetVersion] = Reads { json =>
    for {
      id <- (json \ "id").validate[String]
      dateCreated <- (json \ "date_created").validate[OffsetDateTime]
    } yield IconikAssetVersion(id, dateCreated)
  }

  // Spike: the latest version is assumed to be the one to copy
  def latest(versions: List[IconikAssetVersion]): Option[IconikAssetVersion] =
    versions.maxByOption(_.dateCreated.toInstant.toEpochMilli)
}

// A post of an asset to an off-platform destination, e.g. TikTok
case class IconikPublication(
    id: String,
    destinationType: Option[String],
    destinationName: Option[String],
    publishedAt: Option[String],
    status: Option[String],
    // Iconik doesn't say which version of the asset was published, so this is
    // inferred from the publish time. See `withPossibleVersion`.
    possibleVersionId: Option[String] = None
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

  // The most recent version created at or before the time of publication
  def withPossibleVersion(
      publication: IconikPublication,
      versions: List[IconikAssetVersion]
  ): IconikPublication = {
    val publishedAt = publication.publishedAt.flatMap(value =>
      Try(OffsetDateTime.parse(value)).toOption
    )
    val possibleVersion = publishedAt.flatMap(at =>
      versions
        .filterNot(_.dateCreated.isAfter(at))
        .maxByOption(_.dateCreated)
    )
    publication.copy(possibleVersionId = possibleVersion.map(_.id))
  }
}

case class IconikAssetResponse(
    id: String,
    title: String,
    inCollections: List[String],
    metadata: Map[String, List[String]] = Map.empty,
    versions: List[IconikAssetVersion] = Nil
) {
  // Asset metadata fields are lists of values; blank values are ignored
  def metadataValue(field: String): Option[String] =
    metadata.getOrElse(field, Nil).map(_.trim).find(_.nonEmpty)
}

object IconikAssetResponse {
  implicit val reads: Reads[IconikAssetResponse] = Reads { json =>
    for {
      id <- (json \ "id").validate[String]
      title <- (json \ "title").validate[String]
      inCollections <- (json \ "in_collections")
        .validateOpt[List[String]]
        .map(_.getOrElse(Nil))
      metadata = (json \ "metadata")
        .asOpt[Map[String, List[JsValue]]]
        .getOrElse(Map.empty)
        .view
        .mapValues(_.flatMap(_.asOpt[String]))
        .toMap
      // Versions that can't be read are skipped rather than failing the asset
      versions = (json \ "versions")
        .asOpt[List[JsValue]]
        .getOrElse(Nil)
        .flatMap(_.asOpt[IconikAssetVersion])
    } yield IconikAssetResponse(id, title, inCollections, metadata, versions)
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
