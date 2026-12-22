package controllers

import com.gu.media.MediaAtomMakerPermissionsProvider
import data.DataStores
import org.scanamo.DynamoReadError
import util.{AWSConfig, IconikFileUploader, IconikThumbnailUploader}
import com.gu.media.iconik.{
  IconikAssetAtom,
  IconikAssetAtomStore,
  IconikAssetClient,
  IconikCredentials,
  IconikSyncService,
  IconikPublication,
  IconikPublicationClient,
  IconikRequestFailure
}
import com.gu.pandomainauth.PanDomainAuthSettingsRefresher
import com.gu.pandomainauth.model.{
  AuthenticatedUser,
  CookieSettings,
  OAuthSettings,
  PanDomainAuthSettings,
  User
}
import com.gu.pandomainauth.service.{CryptoConf, KeyPair}
import com.typesafe.config.ConfigFactory
import org.mockito.ArgumentMatchers.any
import org.mockito.MockitoSugar.{mock, verifyZeroInteractions, when}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import play.api.Configuration
import play.api.libs.json.Json
import play.api.libs.ws.WSClient
import play.api.mvc.{Action, AnyContent, ControllerComponents}
import play.api.test.{FakeRequest, Helpers}
import play.api.test.Helpers._

import java.security.KeyPairGenerator
import java.time.{Clock, Instant, ZoneOffset}
import scala.concurrent.Future

class IconikPublicationsTest extends AnyFlatSpec with Matchers {
  private val controllerComponents = Helpers.stubControllerComponents()
  private val permissions = mock[MediaAtomMakerPermissionsProvider]
  private val settings = mock[PanDomainAuthSettingsRefresher]
  private val authWsClient = mock[WSClient]
  private val browserUser =
    User("Test", "Editor", "test.editor@guardian.co.uk", None)
  private val keyPair = KeyPairGenerator.getInstance("RSA").generateKeyPair()

  when(settings.system).thenReturn("video")
  when(settings.domain).thenReturn("example.test")
  when(settings.settings).thenReturn(
    PanDomainAuthSettings(
      CryptoConf.SigningAndVerification(
        KeyPair(keyPair.getPublic, keyPair.getPrivate),
        Nil
      ),
      CookieSettings("test-panda"),
      OAuthSettings(
        "test-client",
        "test-secret",
        "https://oauth.example.test",
        None
      ),
      None
    )
  )
  when(permissions.hasPermission(any(), any())).thenReturn(true)

  private val authActions = new PanDomainAuthActions {
    override protected val clock: Clock =
      Clock.fixed(Instant.now(), ZoneOffset.UTC)
    override def conf: Configuration =
      Configuration("secret" -> "test-secret", "host" -> "example.test")
    override def wsClient: WSClient = authWsClient
    override def controllerComponents: ControllerComponents =
      IconikPublicationsTest.this.controllerComponents
    override val panDomainSettings: PanDomainAuthSettingsRefresher = settings
    override def permissionsProvider: MediaAtomMakerPermissionsProvider =
      IconikPublicationsTest.this.permissions
  }

  private val credentials = IconikCredentials("test-app", "test-token")

  private val mapping =
    IconikAssetAtom("asset-1", "atom-1", Instant.now().toString)

  private def callGetPublications(
      client: IconikPublicationClient,
      flagEnabled: Boolean,
      lookup: Either[DynamoReadError, Option[IconikAssetAtom]] = Right(
        Some(mapping)
      )
  ) = callEndpoint(_.getPublications("atom-1"), client, flagEnabled, lookup)

  private def callEndpoint(
      endpoint: IconikController => Action[AnyContent],
      client: IconikPublicationClient,
      flagEnabled: Boolean,
      lookup: Either[DynamoReadError, Option[IconikAssetAtom]]
  ) = {
    val config = ConfigFactory.parseString(
      s"iconik.socials.intergration.enabled = $flagEnabled"
    )
    val stores = mock[DataStores]
    val mappings = mock[IconikAssetAtomStore]
    when(stores.iconikAssetAtomStore).thenReturn(mappings)
    when(mappings.getByAtomId("atom-1")).thenReturn(lookup)
    val controller = new IconikController(
      config,
      mock[AWSConfig],
      authActions,
      stores,
      mock[IconikSyncService[DynamoReadError]],
      mock[IconikAssetClient],
      client,
      credentials,
      mock[IconikFileUploader],
      mock[IconikThumbnailUploader],
      controllerComponents
    )
    val cookie = authActions.generateCookie(
      AuthenticatedUser(
        browserUser,
        "video",
        Set("video"),
        Instant.now().plusSeconds(3600),
        multiFactor = true
      )
    )
    val request: FakeRequest[AnyContent] =
      FakeRequest(GET, "/api/atoms/atom-1/iconik/publications")
        .withCookies(cookie)

    endpoint(controller).apply(request)
  }

  "getPublications" should "return the publications of the asset" in {
    val publication = IconikPublication(
      "pub-1",
      "tiktok",
      "account",
      "2026-12-07T17:25:18+00:00",
      "PUBLISHED",
      Some("Post title")
    )
    val client = mock[IconikPublicationClient]
    when(client.getPublications("asset-1", credentials))
      .thenReturn(Future.successful(Right(List(publication))))

    val result = callGetPublications(client, flagEnabled = true)

    status(result) shouldBe OK
    contentAsJson(result) shouldBe Json.toJson(List(publication))
    (contentAsJson(result) \ 0 \ "destinationType").as[String] shouldBe
      "tiktok"
    (contentAsJson(result) \ 0 \ "title").as[String] shouldBe "Post title"
  }

  it should "be unavailable, and not call Iconik, when the feature switch is off" in {
    val client = mock[IconikPublicationClient]

    status(callGetPublications(client, flagEnabled = false)) shouldBe
      SERVICE_UNAVAILABLE
    verifyZeroInteractions(client)
  }

  it should "return not found when the atom has no Iconik asset" in {
    val client = mock[IconikPublicationClient]

    val result = callGetPublications(client, true, Right(None))

    status(result) shouldBe NOT_FOUND
    verifyZeroInteractions(client)
  }

  it should "map an Iconik failure to a bad gateway" in {
    val client = mock[IconikPublicationClient]
    when(client.getPublications("asset-1", credentials))
      .thenReturn(
        Future.successful(Left(IconikRequestFailure("Iconik unavailable")))
      )

    val result = callGetPublications(client, flagEnabled = true)

    status(result) shouldBe BAD_GATEWAY
    (contentAsJson(result) \ "error").as[String] shouldBe "Iconik unavailable"
  }

  "getAssetOfAtom" should "return the id of the Iconik asset of the atom" in {
    val result = callEndpoint(
      _.getAssetOfAtom("atom-1"),
      mock[IconikPublicationClient],
      flagEnabled = true,
      Right(Some(mapping))
    )

    status(result) shouldBe OK
    contentAsJson(result) shouldBe Json.obj("id" -> mapping.assetId)
  }

  it should "return not found when the atom has no Iconik asset" in {
    val result = callEndpoint(
      _.getAssetOfAtom("atom-1"),
      mock[IconikPublicationClient],
      flagEnabled = true,
      Right(None)
    )

    status(result) shouldBe NOT_FOUND
  }
}
