package com.gu.media.iconik

// Iconik's Library hierarchy is Working Group / [Year] / Commission / Project,
// all of which are collections
object IconikHierarchy {
  sealed trait ResolvedEntity {
    def entityType: IconikSyncEntityType
  }
  case class ResolvedWorkingGroup(id: String, title: String)
      extends ResolvedEntity {
    val entityType = IconikSyncEntityType.WorkingGroup
  }
  case class ResolvedCommission(
      id: String,
      title: String,
      workingGroupId: String,
      workingGroupTitle: String,
      year: Option[String]
  ) extends ResolvedEntity {
    val entityType = IconikSyncEntityType.Commission
  }
  case class ResolvedProject(
      id: String,
      title: String,
      commissionId: String,
      commissionTitle: String,
      workingGroupId: String,
      workingGroupTitle: String,
      commissionYear: Option[String]
  ) extends ResolvedEntity {
    val entityType = IconikSyncEntityType.Project
  }

  def classify(
      id: String,
      nodesFromTop: Vector[(String, IconikCollection)],
      isKnownProject: Boolean
  ): Either[IconikSyncError, ResolvedEntity] = {
    def isFourDigitYear(title: String): Boolean = title.matches("\\d{4}")

    nodesFromTop match {
      case Vector((wgId, wgCol)) =>
        Right(ResolvedWorkingGroup(wgId, wgCol.title))

      case Vector((wgId, wgCol), (commId, commCol)) =>
        Right(
          ResolvedCommission(
            id = commId,
            title = commCol.title,
            workingGroupId = wgId,
            workingGroupTitle = wgCol.title,
            year = None
          )
        )

      case Vector((wgId, wgCol), (midId, midCol), (leafId, leafCol)) =>
        if (isFourDigitYear(midCol.title) && !isKnownProject) {
          Right(
            ResolvedCommission(
              id = leafId,
              title = leafCol.title,
              workingGroupId = wgId,
              workingGroupTitle = wgCol.title,
              year = Some(midCol.title)
            )
          )
        } else {
          Right(
            ResolvedProject(
              id = leafId,
              title = leafCol.title,
              commissionId = midId,
              commissionTitle = midCol.title,
              workingGroupId = wgId,
              workingGroupTitle = wgCol.title,
              commissionYear = None
            )
          )
        }

      case Vector(
            (wgId, wgCol),
            (_, yearCol),
            (commId, commCol),
            (projId, projCol)
          ) if isFourDigitYear(yearCol.title) =>
        Right(
          ResolvedProject(
            id = projId,
            title = projCol.title,
            commissionId = commId,
            commissionTitle = commCol.title,
            workingGroupId = wgId,
            workingGroupTitle = wgCol.title,
            commissionYear = Some(yearCol.title)
          )
        )

      case _ =>
        Left(
          SyncInvalidHierarchy(
            id,
            "Collection does not match Working Group / [Year] / Commission / Project hierarchy"
          )
        )
    }
  }
}
