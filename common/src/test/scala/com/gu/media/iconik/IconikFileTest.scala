package com.gu.media.iconik

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.time.OffsetDateTime

class IconikFileTest extends AnyFunSuite with Matchers {
  private def file(
      id: String,
      path: Option[String],
      status: String,
      dateCreated: Option[String] = None
  ) =
    IconikFile(
      id,
      "clip.mp4",
      100,
      path,
      Some(status),
      dateCreated.map(OffsetDateTime.parse)
    )

  test("selects the latest closed file") {
    val files = List(
      file("open", None, "OPEN", Some("2026-03-09T00:00:00+00:00")),
      file("old", None, "CLOSED", Some("2026-03-04T12:18:29.102000+00:00")),
      file("new", None, "CLOSED", Some("2026-03-06T15:19:32.897000+00:00"))
    )

    IconikFile.selectSourceFile(files).map(_.id) shouldBe Some("new")
  }

  test("selects the first closed file when none have dates") {
    val files = List(
      file("open", None, "OPEN"),
      file("first-closed", None, "CLOSED"),
      file("second-closed", None, "CLOSED")
    )

    IconikFile.selectSourceFile(files).map(_.id) shouldBe Some("first-closed")
  }

  test("selects the latest asset version") {
    val versions = List(
      IconikAssetVersion("v1", OffsetDateTime.parse("2026-02-01T00:00:00Z")),
      IconikAssetVersion("v2", OffsetDateTime.parse("2026-03-01T00:00:00Z")),
      IconikAssetVersion("v0", OffsetDateTime.parse("2026-01-01T00:00:00Z"))
    )

    IconikAssetVersion.latest(versions).map(_.id) shouldBe Some("v2")
    IconikAssetVersion.latest(Nil) shouldBe None
  }

  test("returns None when no file is closed") {
    val files = List(file("open", Some("Multimedia Production/A"), "OPEN"))

    IconikFile.selectSourceFile(files) shouldBe None
  }
}
