package com.gu.media.instagram

import com.gu.media.model.{Asset, AssetType, Platform}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

class InstagramPostTest extends AnyFunSuite with Matchers {
  private def asset(version: Long, id: String, mimeType: String) =
    Asset(
      AssetType.Video,
      version,
      id,
      Platform.Url,
      Some(mimeType),
      None,
      None,
      None,
      None
    )

  test("builds the caption from the title and description") {
    InstagramPost.caption("Title", Some("Description")) shouldBe
      "Title\n\nDescription"
    InstagramPost.caption(" Title ", Some("  ")) shouldBe "Title"
    InstagramPost.caption("Title", None) shouldBe "Title"
  }

  test("limits the caption to the Instagram maximum") {
    InstagramPost
      .caption("Title", Some("a" * 3000))
      .length shouldBe InstagramPost.MaxCaptionLength
  }

  test("uses the mp4 of the active version") {
    val assets = List(
      asset(1, "https://v/1.m3u8", "application/vnd.apple.mpegurl"),
      asset(1, "https://v/1.mp4", "video/mp4"),
      asset(2, "https://v/2.mp4", "video/mp4")
    )

    InstagramPost.videoUrl(assets, Some(2)) shouldBe Some(
      "https://v/2.mp4"
    )
  }

  test("has no video url without an active mp4") {
    val assets = List(
      asset(1, "https://v/1.mp4", "video/mp4"),
      asset(2, "https://v/2.mp4", "video/mp4")
    )

    InstagramPost.videoUrl(assets, None) shouldBe None
    InstagramPost.videoUrl(assets, Some(3)) shouldBe None
    InstagramPost.videoUrl(Nil, None) shouldBe None
  }

  test("reads the credentials secret") {
    InstagramCredentials.fromSecret(
      """{"account-id": "123", "token": "abc"}"""
    ) shouldBe InstagramCredentials("123", "abc")

    an[IllegalStateException] should be thrownBy
      InstagramCredentials.fromSecret("""{"token": "abc"}""")
  }
}
