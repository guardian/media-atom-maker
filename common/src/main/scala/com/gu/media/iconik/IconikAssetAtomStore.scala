package com.gu.media.iconik

import com.gu.media.aws.DynamoAccess
import org.scanamo.generic.semiauto._
import org.scanamo.syntax._
import org.scanamo.{
  ConditionNotMet,
  DynamoFormat,
  DynamoReadError,
  ScanamoError,
  Table
}

import java.time.Instant

case class IconikAssetAtom(
    assetId: String,
    atomId: String,
    createdAt: String,
    uploadedFileId: Option[String] = None,
    uploadId: Option[String] = None,
    publications: Option[List[IconikPublication]] = None,
    publicationsUpdatedAt: Option[String] = None,
    // The title last written to the atom from Iconik, so MAM edits can be
    // told apart from titles Iconik set
    syncedTitle: Option[String] = None,
    syncedAt: Option[String] = None
)

object IconikAssetAtom {
  implicit def publicationFormat: DynamoFormat[IconikPublication] =
    deriveDynamoFormat

  implicit def dynamoFormat: DynamoFormat[IconikAssetAtom] =
    deriveDynamoFormat
}

/** Records which atom was created for an Iconik asset. */
class IconikAssetAtomStore(aws: DynamoAccess, tableName: String) {
  import IconikAssetAtom.publicationFormat
  import IconikAssetAtomStore.AtomIdIndex

  private val table = Table[IconikAssetAtom](tableName)

  def getByAssetId(
      assetId: String
  ): Either[DynamoReadError, Option[IconikAssetAtom]] =
    aws.scanamo
      .exec(table.consistently.get("assetId" === assetId))
      .map(_.map(Some(_)))
      .getOrElse(Right(None))

  /** Uses the `atomId` global secondary index. */
  def getByAtomId(
      atomId: String
  ): Either[DynamoReadError, Option[IconikAssetAtom]] =
    aws.scanamo
      .exec(table.index(AtomIdIndex).query("atomId" === atomId))
      .headOption
      .map(_.map(Some(_)))
      .getOrElse(Right(None))

  /** Replaces the asset's stored publications. Returns false if the asset has
    * no atom, so publications of assets MAM doesn't know about are ignored.
    */
  def recordPublications(
      assetId: String,
      publications: List[IconikPublication]
  ): Either[ScanamoError, Boolean] =
    aws.scanamo.exec(
      table
        .when(attributeExists("assetId"))
        .update(
          "assetId" === assetId,
          set("publications", publications) and
            set("publicationsUpdatedAt", Instant.now().toString)
        )
    ) match {
      case Right(_)                 => Right(true)
      case Left(ConditionNotMet(_)) => Right(false)
      case Left(error)              => Left(error)
    }

  /** Stores the mapping unless the asset already has one. Returns the mapping
    * that is stored afterwards, so repeated deliveries for the same asset all
    * get the same atom ID.
    */
  def getOrClaim(
      assetId: String,
      atomId: String,
      title: String
  ): Either[DynamoReadError, IconikAssetAtom] = {
    val now = Instant.now().toString
    val claim = IconikAssetAtom(
      assetId,
      atomId,
      now,
      syncedTitle = Some(title),
      syncedAt = Some(now)
    )
    aws.scanamo.exec(
      table.when(attributeNotExists("assetId")).put(claim)
    ) match {
      case Right(_)                     => Right(claim)
      case Left(ConditionNotMet(_))     => getExisting(assetId, claim)
      case Left(error: DynamoReadError) => Left(error)
    }
  }

  private def getExisting(
      assetId: String,
      claim: IconikAssetAtom
  ): Either[DynamoReadError, IconikAssetAtom] =
    aws.scanamo.exec(table.get("assetId" === assetId)) match {
      case Some(existing) => existing
      case None =>
        getOrClaim(claim.assetId, claim.atomId, claim.syncedTitle.getOrElse(""))
    }

  /** Records the title that was written to the atom from Iconik */
  def recordSyncedTitle(
      assetId: String,
      title: String
  ): Either[ScanamoError, Unit] =
    aws.scanamo
      .exec(
        table
          .when(attributeExists("assetId"))
          .update(
            "assetId" === assetId,
            set("syncedTitle", title) and
              set("syncedAt", Instant.now().toString)
          )
      )
      .map(_ => ())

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

object IconikAssetAtomStore {
  val AtomIdIndex = "atomId-index"
}
