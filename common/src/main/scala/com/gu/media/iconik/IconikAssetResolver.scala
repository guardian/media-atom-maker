package com.gu.media.iconik

import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

case class IconikAsset(
    assetId: String,
    title: String,
    description: Option[String],
    source: Option[String],
    projectId: Option[String],
    commissionId: Option[String],
    workingGroupId: Option[String],
    // Why the project or its hierarchy couldn't be fully resolved, if so
    projectError: Option[IconikAssetError] = None
)

sealed trait IconikAssetError {
  def message: String
}

case class IconikAssetNotFound(assetId: String) extends IconikAssetError {
  def message = s"Iconik asset $assetId was not found"
}

case class IconikProjectNotFound(assetId: String) extends IconikAssetError {
  def message = s"Iconik asset $assetId does not belong to a project"
}

case class IconikAmbiguousProject(assetId: String, projectIds: List[String])
    extends IconikAssetError {
  def message =
    s"Iconik asset $assetId belongs to multiple projects: ${projectIds.mkString(", ")}"
}

case class IconikAssetRequestError(failure: IconikRequestFailure)
    extends IconikAssetError {
  def message: String = failure.message
}

// The commission and working group stored for a project already synced into MAM
case class IconikStoredHierarchy(commissionId: String, workingGroupId: String)

// Finds the project an Iconik asset belongs to, along with the project's
// commission and working group. The asset's collections are matched against the
// projects already synced into MAM, which hold the commission and working group.
class IconikAssetResolver(
    client: IconikAssetClient,
    credentials: IconikCredentials,
    storedProject: String => Future[Option[IconikStoredHierarchy]]
)(implicit executionContext: ExecutionContext) {

  private case class ProjectLookup(
      projectId: Option[String],
      hierarchy: Option[IconikStoredHierarchy],
      error: Option[IconikAssetError]
  )

  // Only failing to find the asset itself is an error. A missing project is
  // reported as `projectError` so the atom can still be created.
  def resolve(
      assetId: String
  ): Future[Either[IconikAssetError, IconikAsset]] =
    client.getAsset(assetId, credentials).flatMap {
      case Left(failure) =>
        Future.successful(Left(IconikAssetRequestError(failure)))
      case Right(None) =>
        Future.successful(Left(IconikAssetNotFound(assetId)))
      case Right(Some(asset)) =>
        // The metadata doesn't depend on the project, so apply it first
        val base = IconikAsset(
          asset.id,
          asset.metadataValue("zype_title").getOrElse(asset.title),
          asset.metadataValue("zype_description"),
          asset.metadataValue("ContentSource"),
          projectId = None,
          commissionId = None,
          workingGroupId = None
        )
        lookupProject(asset)
          .recover { case NonFatal(error) =>
            ProjectLookup(
              None,
              None,
              Some(
                IconikAssetRequestError(
                  IconikRequestFailure(
                    s"Failed to look up the project of asset ${asset.id}",
                    Some(error)
                  )
                )
              )
            )
          }
          .map { lookup =>
            Right(
              base.copy(
                projectId = lookup.projectId,
                commissionId = lookup.hierarchy.map(_.commissionId),
                workingGroupId = lookup.hierarchy.map(_.workingGroupId),
                projectError = lookup.error
              )
            )
          }
    }

  private def lookupProject(
      asset: IconikAssetResponse
  ): Future[ProjectLookup] =
    Future
      .traverse(asset.inCollections.distinct)(collectionId =>
        storedProject(collectionId).map(_.map(collectionId -> _))
      )
      .map(_.flatten match {
        case Nil =>
          ProjectLookup(None, None, Some(IconikProjectNotFound(asset.id)))
        case (projectId, hierarchy) :: Nil =>
          ProjectLookup(Some(projectId), Some(hierarchy), None)
        case many =>
          ProjectLookup(
            None,
            None,
            Some(IconikAmbiguousProject(asset.id, many.map(_._1)))
          )
      })
}
