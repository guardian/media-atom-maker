package com.gu.media.iconik

import com.gu.media.TestHelpers.emptyAppMediaAtom
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import play.api.libs.json.Json

class IconikMetadataSyncTest extends AnyFunSuite with Matchers {
  private val asset = IconikAsset(
    "asset-1",
    "Renamed in Iconik",
    durationMillis = Some(40500L)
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
    val updated =
      IconikMetadataSync.changes(asset, atom, mapping, Some(asset.title))
    updated.map(_.title) shouldBe Some("Renamed in Iconik")
    updated.flatMap(_.duration) shouldBe Some(40L)
  }

  test("does not overwrite a title edited in MAM") {
    val edited = atom.copy(title = "Edited in MAM", duration = Some(40L))
    IconikMetadataSync.changes(
      asset,
      edited,
      mapping,
      Some(asset.title)
    ) shouldBe None
  }

  test("does not overwrite an existing duration") {
    val withDuration = atom.copy(duration = Some(12L))
    IconikMetadataSync
      .changes(asset, withDuration, mapping, Some(asset.title))
      .flatMap(_.duration) shouldBe Some(12L)
  }

  test("returns None when nothing has changed") {
    val synced = atom.copy(title = "Renamed in Iconik", duration = Some(40L))
    IconikMetadataSync.changes(
      asset,
      synced,
      mapping.copy(syncedTitle = Some("Renamed in Iconik")),
      Some(asset.title)
    ) shouldBe None
  }

  test("replaces a title that was previously synced from zype_title") {
    IconikMetadataSync
      .changes(
        asset,
        atom.copy(title = "Editorial title"),
        mapping.copy(syncedTitle = Some("Editorial title")),
        Some(asset.title)
      )
      .map(_.title) shouldBe Some("Renamed in Iconik")
  }

  test("keeps the existing title when the source title is missing") {
    val updated = IconikMetadataSync.changes(asset, atom, mapping, None)
    updated.map(_.title) shouldBe Some("clip.mp4")
    updated.flatMap(_.duration) shouldBe Some(40L)
  }

  test("reads the duration from the asset and ignores zype_title") {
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
      durationMillis = Some(40000L)
    )
  }

  test("tolerates a missing duration") {
    Json
      .obj(
        "id" -> "asset-1",
        "title" -> "clip.mp4",
        "duration_milliseconds" -> Json.toJson(None: Option[Long])
      )
      .as[IconikAsset] shouldBe IconikAsset("asset-1", "clip.mp4")
  }
}
