package com.gu.media.iconik

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.{Await, ExecutionContext, Future}
import scala.concurrent.duration._

class IconikAssetResolverTest extends AnyFlatSpec with Matchers {
  private implicit val executionContext: ExecutionContext =
    ExecutionContext.global

  private val credentials = IconikCredentials("test-app", "test-token")

  // root / wg / commission / project-1 and project-2
  private val collections = Map(
    "folder-a" -> IconikCollection("Folder A", Some("project-1")),
    "folder-b" -> IconikCollection("Folder B", Some("project-2")),
    "project-1" -> IconikCollection(
      "Project 1",
      Some("commission"),
      Some("Project 1 name"),
      List("root", "wg", "commission")
    ),
    "project-2" -> IconikCollection(
      "Project 2",
      Some("commission"),
      Some("Project 2 name"),
      List("root", "wg", "commission")
    ),
    "orphan" -> IconikCollection("Orphan", Some("root")),
    // root / wg / year / commission / project
    "year-project" -> IconikCollection(
      "Year project",
      Some("year-commission"),
      Some("Year project name"),
      List("root", "wg", "year", "year-commission")
    ),
    "shallow-project" -> IconikCollection(
      "Shallow",
      Some("wg"),
      Some("Shallow name"),
      List("root", "wg")
    )
  )

  private def resolver(
      assets: Map[String, List[String]],
      stored: Map[String, IconikStoredHierarchy] = Map.empty,
      failingCollection: Option[String] = None
  ) =
    new IconikAssetResolver(
      new IconikAssetClient with IconikCollectionClient {
        override def getAsset(assetId: String, credentials: IconikCredentials) =
          Future.successful(
            Right(
              assets.get(assetId).map(IconikAssetResponse(assetId, "Asset", _))
            )
          )

        override def getCollection(
            entityId: String,
            credentials: IconikCredentials
        ) =
          Future.successful(
            if (failingCollection.contains(entityId))
              Left(IconikRequestFailure("boom"))
            else Right(collections.get(entityId))
          )
      },
      credentials,
      projectId => Future.successful(stored.get(projectId))
    )

  private def resolve(
      r: IconikAssetResolver,
      assetId: String
  ) = Await.result(r.resolve(assetId), 5.seconds)

  "IconikAssetResolver" should "find the project from the asset's collections and read its hierarchy from the stored project" in {
    val r = resolver(
      Map("asset" -> List("folder-a")),
      stored =
        Map("project-1" -> IconikStoredHierarchy("stored-c", "stored-wg"))
    )
    resolve(r, "asset") shouldBe Right(
      IconikAsset(
        "asset",
        "Asset",
        "project-1",
        "stored-c",
        "stored-wg"
      )
    )
  }

  it should "fall back to the project's parents when the project isn't stored" in {
    val r = resolver(Map("asset" -> List("folder-a", "project-1")))
    resolve(r, "asset") shouldBe Right(
      IconikAsset(
        "asset",
        "Asset",
        "project-1",
        "commission",
        "wg"
      )
    )
  }

  it should "use the working group and commission regardless of a year level" in {
    val r = resolver(Map("asset" -> List("year-project")))
    resolve(r, "asset") shouldBe Right(
      IconikAsset(
        "asset",
        "Asset",
        "year-project",
        "year-commission",
        "wg"
      )
    )
  }

  it should "report missing assets, missing projects and ambiguous projects" in {
    val r = resolver(
      Map(
        "none" -> List("orphan"),
        "both" -> List("folder-a", "folder-b")
      )
    )
    resolve(r, "unknown") shouldBe Left(IconikAssetNotFound("unknown"))
    resolve(r, "none") shouldBe Left(IconikProjectNotFound("none"))
    resolve(r, "both") shouldBe Left(
      IconikAmbiguousProject("both", List("project-1", "project-2"))
    )
  }

  it should "reject unstored projects that aren't under a commission" in {
    val r = resolver(Map("asset" -> List("shallow-project")))
    resolve(r, "asset").left.toOption.get shouldBe a[
      IconikInvalidProjectHierarchy
    ]
  }

  it should "surface Iconik request failures" in {
    val r = resolver(
      Map("asset" -> List("folder-a")),
      failingCollection = Some("project-1")
    )
    resolve(r, "asset") shouldBe Left(
      IconikAssetRequestError(IconikRequestFailure("boom"))
    )
  }
}
