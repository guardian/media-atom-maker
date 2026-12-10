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
      "title" -> "Ignored"
    )

    json.as[IconikPublication] shouldBe IconikPublication(
      "pub-1",
      Some("tiktok"),
      Some("peterbaker078"),
      Some("2026-12-07T17:25:18.932000+00:00"),
      Some("PUBLISHED")
    )
  }

  test("tolerates missing optional fields and null values") {
    Json
      .obj(
        "id" -> "pub-2",
        "destination_name" -> Json.toJson(Option.empty[String])
      )
      .as[IconikPublication] shouldBe
      IconikPublication("pub-2", None, None, None, None)
  }
}
