package com.gu.media.iconik

import play.api.libs.json._

import java.time.{Instant, LocalDateTime, OffsetDateTime, ZoneOffset}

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

case class IconikKeyframe(
    id: String,
    keyframeType: String,
    status: Option[String],
    width: Option[Int],
    height: Option[Int],
    url: Option[String]
) {
  val isUsable: Boolean = status.contains("CLOSED") && url.isDefined
  val pixels: Long = width.getOrElse(0).toLong * height.getOrElse(0)
}

object IconikKeyframe {
  implicit val reads: Reads[IconikKeyframe] = Reads { json =>
    for {
      id <- (json \ "id").validate[String]
      keyframeType <- (json \ "type").validate[String]
      status <- (json \ "status").validateOpt[String]
      width <- (json \ "resolution" \ "width").validateOpt[Int]
      height <- (json \ "resolution" \ "height").validateOpt[Int]
      url <- (json \ "url").validateOpt[String]
    } yield IconikKeyframe(id, keyframeType, status, width, height, url)
  }
}

object IconikTimestamp {
  def parse(value: String): Option[Instant] =
    Try(OffsetDateTime.parse(value).toInstant).toOption
      .orElse(
        Try(LocalDateTime.parse(value).toInstant(ZoneOffset.UTC)).toOption
      )
}

case class IconikAssetVersion(id: String, dateCreated: Instant)

object IconikAssetVersion {
  implicit val reads: Reads[IconikAssetVersion] = Reads { json =>
    for {
      id <- (json \ "id").validate[String]
      dateCreated <- (json \ "date_created").validate[String].flatMap { s =>
        IconikTimestamp
          .parse(s)
          .map(JsSuccess(_))
          .getOrElse(JsError(s"invalid date_created: $s"))
      }
    } yield IconikAssetVersion(id, dateCreated)
  }
}

case class IconikAsset(
    id: String,
    title: String,
    files: List[IconikFile] = Nil,
    metadata: Map[String, List[String]] = Map.empty,
    keyframes: List[IconikKeyframe] = Nil,
    customPoster: Option[String] = None,
    customKeyframe: Option[String] = None,
    versions: List[IconikAssetVersion] = Nil
) {
  // Iconik always publishes the latest version, but the publish event doesn't send
  // a version id, so unfortunately we have to resort to comparing timestamps.
  def versionPublishedAt(publishedAt: Instant): Option[IconikAssetVersion] =
    versions
      .filter(!_.dateCreated.isAfter(publishedAt))
      .maxByOption(_.dateCreated)

  def metadataValue(field: String): Option[String] =
    metadata.getOrElse(field, Nil).map(_.trim).find(_.nonEmpty)

  // The keyframe to use as the thumbnail:
  // 1. The asset's custom poster
  // 2. The asset's custom keyframe
  // 3. The asset's largest default keyframe with CLOSED status
  def thumbnailKeyframe: Option[IconikKeyframe] = {
    def customKeyframeWithId(id: Option[String]) =
      id.flatMap(keyframeId =>
        keyframes.find(k => k.id == keyframeId && k.isUsable)
      )

    customKeyframeWithId(customPoster)
      .orElse(customKeyframeWithId(customKeyframe))
      .orElse(
        keyframes
          .filter(k => k.keyframeType == "KEYFRAME" && k.isUsable)
          .maxByOption(_.pixels)
      )
  }
}

object IconikAsset {
  implicit val reads: Reads[IconikAsset] = Reads { json =>
    for {
      id <- (json \ "id").validate[String]
      title <- (json \ "title").validate[String]
      files <- (json \ "files")
        .validateOpt[List[IconikFile]]
        .map(_.getOrElse(Nil))
      metadata <- (json \ "metadata")
        .validateOpt[Map[String, JsValue]]
        .map(_.getOrElse(Map.empty).map { case (field, value) =>
          field -> (value match {
            case JsArray(values) =>
              values.collect { case JsString(v) => v }.toList
            case _ => Nil
          })
        })
      keyframes <- (json \ "keyframes")
        .validateOpt[List[IconikKeyframe]]
        .map(_.getOrElse(Nil))
      customPoster <- (json \ "custom_poster").validateOpt[String]
      customKeyframe <- (json \ "custom_keyframe").validateOpt[String]
      versions <- (json \ "versions")
        .validateOpt[List[IconikAssetVersion]]
        .map(_.getOrElse(Nil))
    } yield IconikAsset(
      id,
      title,
      files,
      metadata,
      keyframes,
      customPoster,
      customKeyframe,
      versions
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

case class IconikPublication(
    id: String,
    destinationType: String,
    destinationName: String,
    publishedAt: String,
    status: String,
    title: Option[String],
    externalLink: Option[String] = None
)

object IconikPublication {
  implicit val reads: Reads[IconikPublication] = Reads { json =>
    for {
      id <- (json \ "id").validate[String]
      destinationType <- (json \ "destination_type").validate[String]
      destinationName <- (json \ "destination_name").validate[String]
      publishedAt <- (json \ "date_published_at").validate[String]
      status <- (json \ "publication_status").validate[String]
      title <- (json \ "title").validateOpt[String]
      externalLink <- (json \ "external_link").validateOpt[String]
    } yield IconikPublication(
      id,
      destinationType,
      destinationName,
      publishedAt,
      status,
      title,
      externalLink
    )
  }

  implicit val writes: OWrites[IconikPublication] = Json.writes
}

case class IconikRequestFailure(
    message: String,
    cause: Option[Throwable] = None
) extends IconikValidationError
