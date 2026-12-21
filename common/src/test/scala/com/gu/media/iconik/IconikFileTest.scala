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
}
