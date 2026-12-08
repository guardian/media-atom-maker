package com.gu.media.iconik

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import play.api.libs.json.Json

import java.time.OffsetDateTime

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

  private def version(id: String, dateCreated: String) =
    IconikAssetVersion(id, OffsetDateTime.parse(dateCreated))

  private val versions = List(
    version("v1", "2026-12-01T10:00:00.000000+00:00"),
    version("v3", "2026-12-09T10:00:00.000000+00:00"),
    version("v2", "2026-12-05T10:00:00.000000+00:00")
  )

  private def publishedAt(value: Option[String]) =
    IconikPublication("pub", None, None, value, None)

  test("infers the latest version created before the publish time") {
    IconikPublication
      .withPossibleVersion(
        publishedAt(Some("2026-12-07T17:25:18.932000+00:00")),
        versions
      )
      .possibleVersionId shouldBe Some("v2")
  }

  test("includes a version created at the publish time") {
    IconikPublication
      .withPossibleVersion(
        publishedAt(Some("2026-12-09T10:00:00.000000+00:00")),
        versions
      )
      .possibleVersionId shouldBe Some("v3")
  }

  test("has no possible version when none existed or the time is unknown") {
    IconikPublication
      .withPossibleVersion(
        publishedAt(Some("2026-11-01T00:00:00+00:00")),
        versions
      )
      .possibleVersionId shouldBe None
    IconikPublication
      .withPossibleVersion(publishedAt(None), versions)
      .possibleVersionId shouldBe None
    IconikPublication
      .withPossibleVersion(publishedAt(Some("not a date")), versions)
      .possibleVersionId shouldBe None
  }

  test("skips unreadable versions when reading an asset") {
    Json
      .obj(
        "id" -> "asset",
        "title" -> "Asset",
        "versions" -> Json.arr(
          Json.obj("id" -> "v1", "date_created" -> "2026-12-01T10:00:00+00:00"),
          Json.obj("id" -> "bad")
        )
      )
      .as[IconikAssetResponse]
      .versions shouldBe List(version("v1", "2026-12-01T10:00:00+00:00"))
  }
}
