package com.gu.media.iconik

import com.gu.media.aws.DynamoAccess
import org.scanamo.generic.semiauto._
import org.scanamo.syntax._
import org.scanamo.{ConditionNotMet, DynamoFormat, DynamoReadError, Table}

import java.time.Instant

case class IconikAssetAtom(assetId: String, atomId: String, createdAt: String)

object IconikAssetAtom {
  implicit def dynamoFormat: DynamoFormat[IconikAssetAtom] =
    deriveDynamoFormat
}

/** Records which atom was created for an Iconik asset. */
class IconikAssetAtomStore(aws: DynamoAccess, tableName: String) {
  private val table = Table[IconikAssetAtom](tableName)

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

  private def getExisting(
      assetId: String,
      claim: IconikAssetAtom
  ): Either[DynamoReadError, IconikAssetAtom] =
    aws.scanamo.exec(table.get("assetId" === assetId)) match {
      case Some(existing) => existing
      case None           => getOrClaim(claim.assetId, claim.atomId)
    }
}
