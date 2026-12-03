package com.gu.media.iconik

import scala.concurrent.{ExecutionContext, Future}

case class IconikAsset(
    assetId: String,
    title: String,
    projectId: String,
    commissionId: String,
    workingGroupId: String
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

case class IconikInvalidProjectHierarchy(projectId: String, reason: String)
    extends IconikAssetError {
  def message =
    s"Iconik project $projectId has an unexpected hierarchy: $reason"
}

case class IconikAssetRequestError(failure: IconikRequestFailure)
    extends IconikAssetError {
  def message: String = failure.message
}

// The commission and working group stored for a project already synced into MAM
case class IconikStoredHierarchy(commissionId: String, workingGroupId: String)

// Finds the project an Iconik asset belongs to, along with the project's
// commission and working group. Projects are Iconik collections that have a
// `ProjectName` metadata field. The commission and working group come from the
// stored project if it has been synced, otherwise from the project collection's
// `parents` (ordered from the library root: root, working group, [year],
// commission).
class IconikAssetResolver(
    client: IconikAssetClient with IconikCollectionClient,
    credentials: IconikCredentials,
    storedHierarchy: String => Future[Option[IconikStoredHierarchy]]
)(implicit executionContext: ExecutionContext) {
  private val maxHierarchyDepth = 20

  private type CollectionResult =
    Either[IconikRequestFailure, Option[(String, IconikCollection)]]
  private type Resolution[A] = Either[IconikAssetError, A]

  def resolve(
      assetId: String
  ): Future[Resolution[IconikAsset]] =
    client.getAsset(assetId, credentials).flatMap {
      case Left(failure) =>
        Future.successful(Left(IconikAssetRequestError(failure)))
      case Right(None) =>
        Future.successful(Left(IconikAssetNotFound(assetId)))
      case Right(Some(asset)) =>
        Future
          .traverse(asset.inCollections)(findProject(_, maxHierarchyDepth))
          .flatMap { results =>
            results.collectFirst { case Left(failure) => failure } match {
              case Some(failure) =>
                Future.successful(Left(IconikAssetRequestError(failure)))
              case None =>
                results
                  .collect { case Right(Some(project)) => project }
                  .distinctBy(_._1) match {
                  case Nil =>
                    Future.successful(Left(IconikProjectNotFound(assetId)))
                  case (projectId, project) :: Nil =>
                    resolveHierarchy(asset, projectId, project)
                  case many =>
                    Future.successful(
                      Left(IconikAmbiguousProject(assetId, many.map(_._1)))
                    )
                }
            }
          }
    }

  private def resolveHierarchy(
      asset: IconikAssetResponse,
      projectId: String,
      project: IconikCollection
  ): Future[Resolution[IconikAsset]] =
    storedHierarchy(projectId).map { stored =>
      stored
        .map(Right(_))
        .getOrElse(fromParents(projectId, project))
        .map(hierarchy =>
          IconikAsset(
            asset.id,
            asset.title,
            projectId,
            hierarchy.commissionId,
            hierarchy.workingGroupId
          )
        )
    }

  private def fromParents(
      projectId: String,
      project: IconikCollection
  ): Resolution[IconikStoredHierarchy] =
    (project.parentId, project.parents.lift(1)) match {
      // The commission is the direct parent, so it can't also be the library
      // root or the working group
      case (Some(commissionId), Some(workingGroupId))
          if project.parents.size >= 3 && commissionId != workingGroupId =>
        Right(IconikStoredHierarchy(commissionId, workingGroupId))
      case _ =>
        Left(
          IconikInvalidProjectHierarchy(
            projectId,
            "not nested under a working group and commission"
          )
        )
    }

  // Walks up from the collection until it finds the project
  private def findProject(
      collectionId: String,
      remainingDepth: Int
  ): Future[CollectionResult] =
    if (remainingDepth <= 0) Future.successful(Right(None))
    else
      client.getCollection(collectionId, credentials).flatMap {
        case Left(failure) => Future.successful(Left(failure))
        case Right(None)   => Future.successful(Right(None))
        case Right(Some(collection)) if collection.projectName.isDefined =>
          Future.successful(Right(Some(collectionId -> collection)))
        case Right(Some(collection)) =>
          collection.parentId match {
            case Some(parentId) => findProject(parentId, remainingDepth - 1)
            case None           => Future.successful(Right(None))
          }
      }
}
