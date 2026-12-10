package com.gu.media.iconik

import com.gu.media.TestHelpers.emptyAppMediaAtom
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import play.api.libs.json.Json

class IconikMetadataSyncTest extends AnyFunSuite with Matchers {
  private val asset = IconikAsset(
    "asset-1",
    "clip.mp4",
    durationMillis = Some(40500L),
    zypeTitle = Some("Editorial title")
  )
  private val atom =
    emptyAppMediaAtom.copy(id = "atom-1", title = "clip.mp4", duration = None)
  private val mapping = IconikAssetAtom(
    "asset-1",
    "atom-1",
    "2026-12-10T00:00:00Z",
    syncedTitle = Some("clip.mp4")
  )

  test("fills in the title and duration in seconds") {
    val updated = IconikMetadataSync.changes(asset, atom, mapping)
    updated.map(_.title) shouldBe Some("Editorial title")
    updated.flatMap(_.duration) shouldBe Some(40L)
  }

  test("does not overwrite a title edited in MAM") {
    val edited = atom.copy(title = "Edited in MAM", duration = Some(40L))
    IconikMetadataSync.changes(asset, edited, mapping) shouldBe None
  }

  test("does not overwrite an existing duration") {
    val withDuration = atom.copy(duration = Some(12L))
    IconikMetadataSync
      .changes(asset, withDuration, mapping)
      .flatMap(_.duration) shouldBe Some(12L)
  }

  test("returns None when nothing has changed") {
    val synced = atom.copy(title = "Editorial title", duration = Some(40L))
    IconikMetadataSync.changes(
      asset,
      synced,
      mapping.copy(syncedTitle = Some("Editorial title"))
    ) shouldBe None
  }

  test("treats the asset title as synced for mappings without a title") {
    IconikMetadataSync
      .changes(asset, atom, mapping.copy(syncedTitle = None))
      .map(_.title) shouldBe Some("Editorial title")
  }

  test("falls back to the asset title when there is no editorial title") {
    asset.copy(zypeTitle = Some("  ")).atomTitle shouldBe "clip.mp4"
    asset.copy(zypeTitle = None).atomTitle shouldBe "clip.mp4"
  }

  test("reads duration and editorial title from the asset") {
    Json
      .obj(
        "id" -> "asset-1",
        "title" -> "clip.mp4",
        "duration_milliseconds" -> 40000,
        "metadata" -> Json.obj(
          "zype_title" -> Json.arr("Editorial title"),
          "MasterAsset" -> Json.arr(false)
        )
      )
      .as[IconikAsset] shouldBe IconikAsset(
      "asset-1",
      "clip.mp4",
      durationMillis = Some(40000L),
      zypeTitle = Some("Editorial title")
    )
  }

  test("tolerates missing or empty metadata") {
    Json
      .obj(
        "id" -> "asset-1",
        "title" -> "clip.mp4",
        "duration_milliseconds" -> Json.toJson(None: Option[Long]),
        "metadata" -> Json.obj("zype_title" -> Json.arr())
      )
      .as[IconikAsset] shouldBe IconikAsset("asset-1", "clip.mp4")
  }
}
