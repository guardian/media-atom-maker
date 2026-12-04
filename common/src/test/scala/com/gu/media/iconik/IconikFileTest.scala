package com.gu.media.iconik

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

class IconikFileTest extends AnyFunSuite with Matchers {
  private def file(id: String, path: Option[String], status: String) =
    IconikFile(id, "clip.mp4", 100, path, Some(status))

  test("selects the production file rather than the archive copy") {
    val files = List(
      file(
        "archive",
        Some("Multimedia Archive/Multimedia Production/A"),
        "CLOSED"
      ),
      file("production", Some("Multimedia Production/A"), "CLOSED")
    )

    IconikFile.selectSourceFile(files).map(_.id) shouldBe Some("production")
  }

  test("ignores files that are not closed or have no directory path") {
    val files = List(
      file("open", Some("Multimedia Production/A"), "OPEN"),
      IconikFile("no-path", "clip.mp4", 100, None, Some("CLOSED"))
    )

    IconikFile.selectSourceFile(files) shouldBe None
  }
}
