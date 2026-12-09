package com.gu.media.iconik

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.{Await, ExecutionContext, Future}
import scala.concurrent.duration._

class IconikAssetResolverTest extends AnyFlatSpec with Matchers {
  private implicit val executionContext: ExecutionContext =
    ExecutionContext.global

  private val credentials = IconikCredentials("test-app", "test-token")

  private def resolver(
      assets: Map[String, List[String]],
      stored: Map[String, IconikStoredHierarchy] = Map.empty,
      failingStore: Boolean = false,
      metadata: Map[String, List[String]] = Map.empty
  ) =
    new IconikAssetResolver(
      new IconikAssetClient {
        override def getAsset(assetId: String, credentials: IconikCredentials) =
          Future.successful(
            Right(
              assets
                .get(assetId)
                .map(IconikAssetResponse(assetId, "Asset", _, metadata))
            )
          )
      },
      credentials,
      collectionId =>
        if (failingStore) Future.failed(new RuntimeException("boom"))
        else Future.successful(stored.get(collectionId))
    )

  private def resolve(
      r: IconikAssetResolver,
      assetId: String
  ) = Await.result(r.resolve(assetId), 5.seconds)

  private val stored = Map(
    "project-1" -> IconikStoredHierarchy("commission-1", "wg-1"),
    "project-2" -> IconikStoredHierarchy("commission-2", "wg-2")
  )

  "IconikAssetResolver" should "find the stored project among the asset's collections" in {
    val r = resolver(Map("asset" -> List("folder", "project-1")), stored)
    resolve(r, "asset") shouldBe Right(
      IconikAsset(
        "asset",
        "Asset",
        None,
        None,
        Some("project-1"),
        Some("commission-1"),
        Some("wg-1")
      )
    )
  }

  it should "take the title, description and source from the asset's metadata" in {
    val r = resolver(
      Map("asset" -> List("project-1")),
      stored,
      metadata = Map(
        "zype_title" -> List("A headline"),
        "zype_description" -> List("A description"),
        "ContentSource" -> List(" ", "Reuters")
      )
    )
    val asset = resolve(r, "asset").toOption.get
    asset.title shouldBe "A headline"
    asset.description shouldBe Some("A description")
    asset.source shouldBe Some("Reuters")
  }

  it should "only fail when the asset itself can't be found" in {
    val r = resolver(Map("none" -> List("folder")), stored)
    resolve(r, "unknown") shouldBe Left(IconikAssetNotFound("unknown"))
    resolve(r, "none").map(_.projectError) shouldBe Right(
      Some(IconikProjectNotFound("none"))
    )
  }

  it should "report ambiguous projects without failing" in {
    val r = resolver(Map("both" -> List("project-1", "project-2")), stored)
    val asset = resolve(r, "both").toOption.get
    asset.projectId shouldBe None
    asset.projectError shouldBe Some(
      IconikAmbiguousProject("both", List("project-1", "project-2"))
    )
  }

  it should "report store failures without failing" in {
    val r = resolver(Map("asset" -> List("project-1")), failingStore = true)
    resolve(r, "asset").toOption.get.projectError.get shouldBe a[
      IconikAssetRequestError
    ]
  }
}
