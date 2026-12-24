package com.gu.media.iconik

import com.gu.media.aws.DynamoAccess
import org.scanamo.generic.semiauto._
import org.scanamo.syntax._
import org.scanamo.{
  ConditionNotMet,
  DynamoFormat,
  DynamoReadError,
  ScanamoError,
  TypeCoercionError,
  Table
}

import java.time.Instant
import scala.util.Try

case class IconikAssetAtom(
    assetId: String,
    atomId: String,
    createdAt: String,
    uploadedFileId: Option[String] = None,
    uploadId: Option[String] = None,
    // MAM atom version -> Iconik asset version ID
    versions: Map[Int, String] = Map.empty
) {
  def atomVersionOf(iconikVersionId: String): Option[Int] =
    versions.collectFirst {
      case (atomVersion, id) if id == iconikVersionId => atomVersion
    }
}

object IconikAssetAtom {
  // DynamoDB map keys must be strings, atom versions are numbers, so here
  // we convert them to and from strings
  implicit val versionsFormat: DynamoFormat[Map[Int, String]] =
    DynamoFormat.xmap[Map[Int, String], Map[String, String]](
      versions =>
        Try(versions.map { case (k, v) => k.toInt -> v }).toEither.left
          .map(TypeCoercionError(_)),
      _.map { case (k, v) => k.toString -> v }
    )

  implicit def dynamoFormat: DynamoFormat[IconikAssetAtom] =
    deriveDynamoFormat
}

/** Records which atom was created for an Iconik asset. */
class IconikAssetAtomStore(aws: DynamoAccess, tableName: String) {
  private val table = Table[IconikAssetAtom](tableName)

  def getByAssetId(
      assetId: String
  ): Either[DynamoReadError, Option[IconikAssetAtom]] =
    aws.scanamo
      .exec(table.consistently.get("assetId" === assetId))
      .map(_.map(Some(_)))
      .getOrElse(Right(None))

  /** Stores the mapping unless the asset already has one. Returns the mapping
    * that is stored afterwards, so repeated deliveries for the same asset all
    * get the same atom ID.
    */
  def getOrClaim(
      assetId: String,
      atomId: String
  ): Either[DynamoReadError, IconikAssetAtom] = {
    val claim = IconikAssetAtom(assetId, atomId, Instant.now().toString)
    aws.scanamo.exec(
      table.when(attributeNotExists("assetId")).put(claim)
    ) match {
      case Right(_)                     => Right(claim)
      case Left(ConditionNotMet(_))     => getExisting(assetId, claim)
      case Left(error: DynamoReadError) => Left(error)
    }
  }

  def getByAtomId(
      atomId: String
  ): Either[DynamoReadError, Option[IconikAssetAtom]] = {
    val results = aws.scanamo.exec(table.filter("atomId" === atomId).scan())
    results.collectFirst { case Left(error) => error } match {
      case Some(error) => Left(error)
      case None        => Right(results.collectFirst { case Right(m) => m })
    }
  }

  private def getExisting(
      assetId: String,
      claim: IconikAssetAtom
  ): Either[DynamoReadError, IconikAssetAtom] =
    aws.scanamo.exec(table.get("assetId" === assetId)) match {
      case Some(existing) => existing
      case None           => getOrClaim(claim.assetId, claim.atomId)
    }

  /** Records that the Iconik file is being uploaded to the asset's atom.
    * Returns false if that file was already claimed, so duplicate webhooks
    * don't start a second upload.
    */
  def claimFileUpload(
      assetId: String,
      fileId: String
  ): Either[ScanamoError, Boolean] =
    aws.scanamo.exec(
      table
        .when(
          attributeExists("assetId") and not("uploadedFileId" === fileId)
        )
        .update(
          "assetId" === assetId,
          set("uploadedFileId", fileId) and remove("uploadId")
        )
    ) match {
      case Right(_)                 => Right(true)
      case Left(ConditionNotMet(_)) => Right(false)
      case Left(error)              => Left(error)
    }

  def recordUploadId(
      assetId: String,
      fileId: String,
      uploadId: String
  ): Either[ScanamoError, Unit] =
    aws.scanamo
      .exec(
        table
          .when("uploadedFileId" === fileId)
          .update("assetId" === assetId, set("uploadId", uploadId))
      )
      .map(_ => ())

  def recordVersion(
      assetId: String,
      atomVersion: Long,
      iconikVersionId: String
  ): Either[ScanamoError, Unit] = {
    val key = "assetId" === assetId
    val addToMap = aws.scanamo.exec(
      table
        .when(attributeExists("versions"))
        .update(
          key,
          set("versions" \ atomVersion.toString, iconikVersionId)
        )
    )
    addToMap match {
      // Rows created before the map existed have no versions attribute yet
      case Left(ConditionNotMet(_)) =>
        aws.scanamo
          .exec(
            table
              .when(attributeExists("assetId"))
              .update(
                key,
                set(
                  "versions",
                  Map(atomVersion.toString -> iconikVersionId)
                )
              )
          )
          .map(_ => ())
      case other => other.map(_ => ())
    }
  }

  /** Undoes [[claimFileUpload]] so a retried webhook can try again. */
  def releaseFileUpload(
      assetId: String,
      fileId: String
  ): Either[ScanamoError, Unit] =
    aws.scanamo
      .exec(
        table
          .when("uploadedFileId" === fileId)
          .update("assetId" === assetId, remove("uploadedFileId"))
      )
      .map(_ => ())
}
