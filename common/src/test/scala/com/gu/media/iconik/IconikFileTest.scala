package com.gu.media.iconik

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

class IconikFileTest extends AnyFunSuite with Matchers {
  private def file(id: String, path: Option[String], status: String) =
    IconikFile(id, "clip.mp4", 100, path, Some(status))

  test("selects the first closed file regardless of directory") {
    val files = List(
      file("open", Some("Multimedia Production/A"), "OPEN"),
      file("first-closed", Some("Multimedia Archive/A"), "CLOSED"),
      file("second-closed", Some("Multimedia Production/A"), "CLOSED")
    )

    IconikFile.selectSourceFile(files).map(_.id) shouldBe Some("first-closed")
  }

  test("returns None when no file is closed") {
    val files = List(file("open", Some("Multimedia Production/A"), "OPEN"))

    IconikFile.selectSourceFile(files) shouldBe None
  }

  private def keyframe(
      id: String,
      width: Int,
      height: Int,
      status: String = "CLOSED",
      keyframeType: String = "KEYFRAME"
  ) =
    IconikKeyframe(
      id,
      keyframeType,
      Some(status),
      Some(width),
      Some(height),
      Some(s"https://iconik.example/$id.jpg")
    )

  private val keyframes = List(
    keyframe("small", 320, 180),
    keyframe("large", 960, 540),
    keyframe("not-closed", 1920, 1080, status = "AWAITED"),
    keyframe("map", 3200, 1800, keyframeType = "KEYFRAME_MAP"),
    keyframe("custom-keyframe", 376, 672),
    keyframe("custom-poster", 1280, 720, keyframeType = "POSTER")
  )

  private def asset(poster: Option[String], custom: Option[String]) =
    IconikAsset(
      "asset",
      "Asset",
      keyframes = keyframes,
      customPoster = poster,
      customKeyframe = custom
    )

  test("thumbnail is the custom poster, over the custom keyframe") {
    asset(Some("custom-poster"), Some("custom-keyframe")).thumbnailKeyframe
      .map(_.id) shouldBe Some("custom-poster")
  }

  test("thumbnail is the custom keyframe when there is no custom poster") {
    asset(None, Some("custom-keyframe")).thumbnailKeyframe
      .map(_.id) shouldBe Some("custom-keyframe")
  }

  test("thumbnail is the largest closed default keyframe otherwise") {
    asset(None, None).thumbnailKeyframe.map(_.id) shouldBe Some("large")
  }

  test("thumbnail skips a custom keyframe that is not usable") {
    asset(Some("missing"), Some("not-closed")).thumbnailKeyframe
      .map(_.id) shouldBe Some("large")
  }

  test("picks the latest version created before the publish time") {
    import java.time.Instant
    val versions = List(
      IconikAssetVersion("v1", Instant.parse("2026-12-21T10:00:00Z")),
      IconikAssetVersion("v3", Instant.parse("2026-12-23T10:00:00Z")),
      IconikAssetVersion("v2", Instant.parse("2026-12-22T10:00:00Z"))
    )
    val iconikAsset = IconikAsset("a", "Asset", versions = versions)

    iconikAsset
      .versionPublishedAt(Instant.parse("2026-12-22T12:00:00Z"))
      .map(_.id) shouldBe Some("v2")
    iconikAsset
      .versionPublishedAt(Instant.parse("2026-12-20T00:00:00Z")) shouldBe None
  }
}
