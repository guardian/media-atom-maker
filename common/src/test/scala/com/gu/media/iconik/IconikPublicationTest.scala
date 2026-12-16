package com.gu.media.iconik

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import play.api.libs.json.Json

class IconikPublicationTest extends AnyFunSuite with Matchers {
  test("reads the publication fields from a search result") {
    val json = Json.obj(
      "id" -> "pub-1",
      "destination_type" -> "tiktok",
      "destination_name" -> "peterbaker078",
      "date_published_at" -> "2026-12-07T17:25:18.932000+00:00",
      "publication_status" -> "PUBLISHED",
      "title" -> "Post title"
    )

    json.as[IconikPublication] shouldBe IconikPublication(
      "pub-1",
      "tiktok",
      "peterbaker078",
      "2026-12-07T17:25:18.932000+00:00",
      "PUBLISHED",
      Some("Post title")
    )
  }

  test("reads a publication without a title") {
    Json
      .obj(
        "id" -> "pub-3",
        "destination_type" -> "tiktok",
        "destination_name" -> "peterbaker078",
        "date_published_at" -> "2026-12-07T17:25:18.932000+00:00",
        "publication_status" -> "PUBLISHED"
      )
      .as[IconikPublication]
      .title shouldBe None
  }

  test("fails to read a publication with a missing field") {
    Json
      .obj("id" -> "pub-2", "destination_type" -> "tiktok")
      .validate[IconikPublication]
      .isError shouldBe true
  }
}
