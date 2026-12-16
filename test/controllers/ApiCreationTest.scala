package controllers

import play.api.mvc.request.RequestTarget

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.gu.atom.data.{
  IDNotFound,
  VersionConflictError,
  PreviewDynamoDataStoreV2,
  PublishedDynamoDataStoreV2
}
import com.gu.atom.play.ReindexController
import com.gu.atom.publish.AtomPublisher
import com.gu.contentatom.thrift.{Atom, ContentAtomEvent, EventType}
import com.gu.media.TestHelpers
import com.gu.media.{Capi, MediaAtomMakerPermissionsProvider, Permissions}
import com.gu.media.iconik.{
  IconikAsset,
  IconikAssetAtom,
  IconikAssetAtomStore,
  IconikAssetClient,
  IconikPublicationClient,
  IconikCredentials,
  IconikFile,
  IconikFileClient,
  IconikPublication,
  IconikRequestFailure,
  IconikSyncService
}
import com.gu.media.model.{
  MediaAtom,
  MediaAtomPublishSettings,
  Platform,
  VideoPlayerFormat,
  User => AtomUser
}
import com.gu.media.telemetry.Telemetry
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
import data.{DataStores, MediaAtomPublishSettingsStore}
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.{any, eq => eqTo}
import org.mockito.MockitoSugar.{
  mock,
  never,
  verify,
  verifyZeroInteractions,
  when
}
import org.scanamo.DynamoReadError
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import play.api.{
  ApplicationLoader,
  BuiltInComponentsFromContext,
  Configuration,
  Environment,
  Mode
}
import play.api.inject.DefaultApplicationLifecycle
import play.api.libs.json.{JsNull, JsValue, Json}
import play.api.libs.ws.WSClient
import play.api.mvc.{
  ControllerComponents,
  DefaultCookieHeaderEncoding,
  DefaultSessionCookieBaker,
  EssentialFilter,
  Headers,
  Session
}
import play.api.test.{FakeRequest, FakeRequestFactory}
import play.api.test.Helpers._
import play.filters.HttpFiltersComponents
import router.Routes
import schedule.GridAPI
import util.{
  AWSConfig,
  IconikFileUploader,
  StartedIconikUpload,
  ThumbnailGenerator,
  YouTube
}

import java.nio.charset.StandardCharsets.UTF_8
import java.security.KeyPairGenerator
import java.time.{Clock, Instant, LocalDate, ZoneOffset}
import java.time.format.DateTimeFormatter
import java.util.{Base64, Locale, UUID}
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import scala.jdk.CollectionConverters._
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Success

class ApiCreationTest extends AnyFlatSpec with Matchers {
  private val secret = "synthetic-mam-hmac-secret"
  private val serviceName = "test-draft-creator"
  private val hmacInstant = Instant.parse("2026-09-20T15:00:00Z")
  private val septemberDate = "Sun, 20 Sep 2026 15:00:00 GMT"
  private val legacySeptemberDate = "Sun, 20 Sept 2026 15:00:00 GMT"
  private val httpDateFormatter = DateTimeFormatter
    .ofPattern("EEE, dd MMM uuuu HH:mm:ss 'GMT'", Locale.US)
    .withZone(ZoneOffset.UTC)
  private val browserUser =
    User("Test", "Editor", "test.editor@guardian.co.uk", None)
  private val payload = Json.obj(
    "title" -> "Test draft",
    "category" -> "News",
    "contentChangeDetails" -> Json.obj("revision" -> 0),
    "keywords" -> Json.arr(),
    "blockAds" -> false,
    "tags" -> Json.arr(),
    "byline" -> Json.arr(),
    "commissioningDesks" -> Json.arr(),
    "atomTagIds" -> Json.arr()
  )

  private val keyPair = KeyPairGenerator.getInstance("RSA").generateKeyPair()
  private val signing = CryptoConf.SigningAndVerification(
    KeyPair(keyPair.getPublic, keyPair.getPrivate),
    Nil
  )

  private def request =
    FakeRequest(POST, "/api/atoms").withBody[JsValue](payload)

  private def hmacHeaders(
      signingSecret: String = secret,
      date: String = septemberDate,
      path: String = "/api/atoms"
  ): Seq[(String, String)] = {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(new SecretKeySpec(signingSecret.getBytes(UTF_8), "HmacSHA256"))
    val signature =
      Base64.getEncoder.encodeToString(
        mac.doFinal(s"$date\n$path".getBytes(UTF_8))
      )
    Seq(
      "X-Gu-Tools-HMAC-Date" -> date,
      "X-Gu-Tools-HMAC-Token" -> s"HMAC $signature",
      "X-Gu-Tools-Service-Name" -> serviceName
    )
  }

  private class TestComponents(
      hmacNow: Instant,
      iconikWebhookEnabled: Boolean = true
  ) extends BuiltInComponentsFromContext(
        ApplicationLoader.Context(
          environment = Environment.simple(mode = Mode.Test),
          // Do not load application.conf: it includes private developer configuration.
          initialConfiguration = Configuration(
            ConfigFactory
              .parseString(s"""
                play.http.secret.key = "synthetic-play-session-secret-for-creation-tests"
                secret = "synthetic-mam-hmac-secret"
                host = "mam.example.test"
                iconik.webhook.enabled = $iconikWebhookEnabled
              """)
              .withFallback(ConfigFactory.defaultReference())
              .resolve()
          ),
          lifecycle = new DefaultApplicationLifecycle(),
          devContext = None
        )
      )
      with HttpFiltersComponents {
    // Match MediaAtomMaker's filter stack without constructing its AWS/OAuth clients.
    override lazy val httpFilters: Seq[EssentialFilter] =
      super.httpFilters.filterNot(_ == allowedHostsFilter)

    val preview = mock[PreviewDynamoDataStoreV2]
    val published = mock[PublishedDynamoDataStoreV2]
    val previewPublisher = mock[AtomPublisher]
    val livePublisher = mock[AtomPublisher]
    val stores = mock[DataStores]
    val permissions = mock[MediaAtomMakerPermissionsProvider]
    val youtube = mock[YouTube]
    val aws = mock[AWSConfig]
    val capi = mock[Capi]
    val thumbnails = mock[ThumbnailGenerator]
    val grid = mock[GridAPI]
    val telemetry = mock[Telemetry]
    val ws = mock[WSClient]
    val uploads = mock[UploadController]
    val settings = mock[PanDomainAuthSettingsRefresher]
    val iconikAssetClient = mock[IconikAssetClient]
    val iconikAssetAtomStore = mock[IconikAssetAtomStore]
    val iconikCredentials = IconikCredentials("test-app-id", "test-token")
    val iconikFileUploader = mock[IconikFileUploader]
    val iconikPublicationClient = mock[IconikPublicationClient]
    val iconikFileClient = mock[IconikFileClient]

    when(stores.iconikAssetAtomStore).thenReturn(iconikAssetAtomStore)
    when(
      iconikAssetClient.setExternalReference(
        any[String],
        any[String],
        any[String],
        any[IconikCredentials]
      )
    ).thenReturn(Future.successful(Right(())))
    when(stores.preview).thenReturn(preview)
    when(stores.published).thenReturn(published)
    when(stores.previewPublisher).thenReturn(previewPublisher)
    when(stores.livePublisher).thenReturn(livePublisher)
    when(preview.createAtom(any[Atom])).thenAnswer((atom: Atom) => Right(atom))
    when(previewPublisher.publishAtomEvent(any[ContentAtomEvent]))
      .thenReturn(Success(()))
    when(permissions.hasPermission(Permissions.basicAccess, browserUser))
      .thenReturn(true)
    when(settings.system).thenReturn("video")
    when(settings.domain).thenReturn("example.test")
    when(settings.settings).thenReturn(
      PanDomainAuthSettings(
        signing,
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

    val auth = new PanDomainAuthActions {
      override protected val clock: Clock =
        Clock.fixed(hmacNow, ZoneOffset.UTC)
      override def conf: Configuration = TestComponents.this.configuration
      override def wsClient: WSClient = ws
      override def controllerComponents: ControllerComponents =
        TestComponents.this.controllerComponents
      override val panDomainSettings: PanDomainAuthSettingsRefresher = settings
      override val permissionsProvider: MediaAtomMakerPermissionsProvider =
        permissions
    }

    private val api = new Api(
      stores,
      configuration,
      auth,
      youtube,
      aws,
      permissions,
      capi,
      thumbnails,
      grid,
      telemetry,
      controllerComponents
    )

    val iconik = new IconikController(
      configuration.underlying,
      aws,
      auth,
      stores,
      mock[IconikSyncService[DynamoReadError]],
      iconikAssetClient,
      iconikPublicationClient,
      iconikFileClient,
      iconikCredentials,
      iconikFileUploader,
      controllerComponents
    )

    override lazy val router = new Routes(
      httpErrorHandler,
      api,
      mock[PlutoController],
      iconik,
      mock[IconikValidationController],
      uploads,
      mock[Youtube],
      mock[ReindexController],
      mock[VideoUIApp],
      mock[Support],
      mock[Login],
      mock[Healthcheck],
      mock[Assets]
    )

    def browserRequest(
        user: User = browserUser,
        multiFactor: Boolean = true,
        withCsrf: Boolean = true
    ): FakeRequest[JsValue] = {
      val authedUser = AuthenticatedUser(
        user,
        "video",
        Set("video"),
        Instant.now().plusSeconds(3600),
        multiFactor
      )
      val cookie = auth.generateCookie(authedUser)
      val cookieEncoding = new DefaultCookieHeaderEncoding()
      val headers = if (withCsrf) {
        val token = csrfTokenProvider.generateToken
        val sessionCookieBaker = new DefaultSessionCookieBaker(
          httpConfiguration.session,
          httpConfiguration.secret,
          cookieSigner
        )
        val sessionCookie =
          sessionCookieBaker.encodeAsCookie(Session(Map("csrfToken" -> token)))
        Seq(
          COOKIE -> cookieEncoding.encodeCookieHeader(
            Seq(cookie, sessionCookie)
          ),
          "Csrf-Token" -> token
        )
      } else Seq(COOKIE -> cookieEncoding.encodeCookieHeader(Seq(cookie)))
      new FakeRequestFactory(requestFactory).apply(
        POST,
        "/api/atoms",
        Headers(headers: _*),
        payload
      )
    }

    def assertNoExternalEffects(): Unit =
      verifyZeroInteractions(
        published,
        livePublisher,
        youtube,
        aws,
        capi,
        thumbnails,
        grid,
        telemetry,
        ws,
        uploads
      )

    def assertRejected(req: FakeRequest[JsValue], expectedStatus: Int): Unit = {
      status(route(application, req).get) shouldBe expectedStatus
      verifyZeroInteractions(preview, previewPublisher)
      assertNoExternalEffects()
    }

    def assertCreated(
        req: FakeRequest[JsValue],
        expectedUser: AtomUser
    ): Unit = {
      val result = route(application, req).get
      status(result) shouldBe CREATED
      val json = contentAsJson(result)
      val id = (json \ "id").as[String]
      UUID.fromString(id).toString shouldBe id
      header(LOCATION, result) shouldBe Some(s"/atom/$id")

      val saved = ArgumentCaptor.forClass(classOf[Atom])
      val event = ArgumentCaptor.forClass(classOf[ContentAtomEvent])
      verify(preview).createAtom(saved.capture())
      verify(previewPublisher).publishAtomEvent(event.capture())
      saved.getValue.id shouldBe id
      event.getValue.atom shouldBe saved.getValue
      event.getValue.eventType shouldBe EventType.Update

      val atom = json.as[MediaAtom]
      atom shouldBe MediaAtom.fromThrift(
        saved.getValue,
        MediaAtomPublishSettings(id)
      )
      atom.title shouldBe "Test draft"
      atom.contentChangeDetails.revision shouldBe 1L
      atom.contentChangeDetails.published shouldBe None
      atom.contentChangeDetails.scheduledLaunch shouldBe None
      atom.contentChangeDetails.lastModified shouldBe atom.contentChangeDetails.created
      atom.contentChangeDetails.created.flatMap(_.user) shouldBe Some(
        expectedUser
      )
      atom.assets shouldBe Nil
      atom.activeVersion shouldBe None
      atom.duration shouldBe None
      assertNoExternalEffects()
    }
  }

  private def withApp(test: TestComponents => Unit): Unit =
    withApp(hmacInstant)(test)

  private def withApp(hmacNow: Instant)(test: TestComponents => Unit): Unit = {
    val components = new TestComponents(hmacNow)
    running(components.application) {
      test(components)
    }
  }

  "POST /api/atoms" should "create a metadata-only preview draft using HMAC without a browser session" in withApp {
    app =>
      app.assertCreated(
        request.withHeaders(hmacHeaders(): _*),
        AtomUser(serviceName, None, None)
      )
      verifyZeroInteractions(app.permissions)
  }

  it should "accept a legacy English Sept date signed exactly as sent" in withApp {
    app =>
      app.assertCreated(
        request.withHeaders(hmacHeaders(date = legacySeptemberDate): _*),
        AtomUser(serviceName, None, None)
      )
  }

  for (month <- 1 to 12) {
    val now =
      LocalDate.of(2026, month, 1).atStartOfDay(ZoneOffset.UTC).toInstant
    val date = httpDateFormatter.format(now)
    it should s"accept the English HTTP date $date regardless of the JVM locale" in withApp(
      now
    ) { app =>
      app.assertCreated(
        request.withHeaders(hmacHeaders(date = date): _*),
        AtomUser(serviceName, None, None)
      )
    }
  }

  for (
    (signedDate, sentDate) <- Seq(
      septemberDate -> legacySeptemberDate,
      legacySeptemberDate -> septemberDate
    )
  ) {
    it should s"reject changing $signedDate to $sentDate without re-signing" in withApp {
      app =>
        app.assertRejected(
          request
            .withHeaders(hmacHeaders(date = signedDate): _*)
            .withHeaders("X-Gu-Tools-HMAC-Date" -> sentDate),
          UNAUTHORIZED
        )
    }
  }

  for (offset <- Seq(-300, 300)) {
    it should s"accept a signed date at the $offset second validity boundary" in withApp {
      app =>
        app.assertCreated(
          request.withHeaders(
            hmacHeaders(
              date = httpDateFormatter.format(hmacInstant.plusSeconds(offset))
            ): _*
          ),
          AtomUser(serviceName, None, None)
        )
    }
  }

  for (offset <- Seq(-301, 301)) {
    it should s"reject a signed date $offset seconds away from the clock" in withApp {
      app =>
        app.assertRejected(
          request.withHeaders(
            hmacHeaders(
              date = httpDateFormatter.format(hmacInstant.plusSeconds(offset))
            ): _*
          ),
          UNAUTHORIZED
        )
    }
  }

  for (
    date <- Seq(
      "not-a-date",
      "Thu, 31 Sep 2026 15:00:00 GMT",
      "Mon, 20 Sep 2026 15:00:00 GMT",
      "Sun, 20 Sep 2026 15:00:00 PST",
      "dim., 20 sept. 2026 15:00:00 GMT",
      "So., 20 Sept. 2026 15:00:00 GMT"
    )
  ) {
    it should s"reject the invalid or non-English HTTP date $date" in withApp {
      app =>
        app.assertRejected(
          request.withHeaders(hmacHeaders(date = date): _*),
          UNAUTHORIZED
        )
    }
  }

  it should "reject a malformed HMAC token" in withApp { app =>
    app.assertRejected(
      request
        .withHeaders(hmacHeaders(): _*)
        .withHeaders("X-Gu-Tools-HMAC-Token" -> "not-an-hmac-token"),
      UNAUTHORIZED
    )
  }

  it should "reject a signature for a different path" in withApp { app =>
    app.assertRejected(
      request.withHeaders(hmacHeaders(path = "/api/pluto/projects"): _*),
      UNAUTHORIZED
    )
  }

  it should "reject an invalid HMAC without creating an atom" in withApp {
    app =>
      app.assertRejected(
        request.withHeaders(hmacHeaders("wrong-secret"): _*),
        UNAUTHORIZED
      )
  }

  it should "reject requests without HMAC or a browser session" in withApp {
    app =>
      app.assertRejected(request, UNAUTHORIZED)
  }

  it should "retain browser authentication and CSRF support without HMAC headers" in withApp {
    app =>
      app.assertCreated(
        app.browserRequest(),
        AtomUser(browserUser.email, Some("Test"), Some("Editor"))
      )
      verify(app.permissions)
        .hasPermission(Permissions.basicAccess, browserUser)
  }

  it should "reject an invalid HMAC even when a valid browser session is present" in withApp {
    app =>
      app.assertRejected(
        app.browserRequest().withHeaders(hmacHeaders("wrong-secret"): _*),
        UNAUTHORIZED
      )
  }

  it should "reject a missing required field after valid HMAC authentication" in withApp {
    app =>
      app.assertRejected(
        request
          .withBody[JsValue](payload - "title")
          .withHeaders(hmacHeaders(): _*),
        BAD_REQUEST
      )
  }

  it should "retain CSRF protection for browser sessions" in withApp { app =>
    app.assertRejected(app.browserRequest(withCsrf = false), FORBIDDEN)
  }

  it should "reject a browser user without basic access" in withApp { app =>
    when(app.permissions.hasPermission(Permissions.basicAccess, browserUser))
      .thenReturn(false)
    app.assertRejected(app.browserRequest(), FORBIDDEN)
  }

  it should "reject a browser user without MFA" in withApp { app =>
    app.assertRejected(app.browserRequest(multiFactor = false), FORBIDDEN)
  }

  it should "reject a browser user outside the Guardian domain even with basic access" in withApp {
    app =>
      val user = browserUser.copy(email = "editor@example.test")
      when(app.permissions.hasPermission(Permissions.basicAccess, user))
        .thenReturn(true)
      app.assertRejected(app.browserRequest(user = user), FORBIDDEN)
  }

  "POST /api/iconik/webhook" should "accept and log JSON with a valid HMAC" in withApp {
    app =>
      val logger = app.iconik.log.asInstanceOf[Logger]
      val appender = new ListAppender[ILoggingEvent]()
      appender.start()
      logger.addAppender(appender)
      try {
        val event = Json.obj(
          "type" -> "collection.updated",
          "id" -> "collection-123",
          "details" -> Json.obj("name" -> "Test collection")
        )
        val webhook = FakeRequest(POST, "/api/iconik/webhook")
          .withBody[JsValue](event)
          .withHeaders(hmacHeaders(path = "/api/iconik/webhook"): _*)

        status(route(app.application, webhook).get) shouldBe OK
        appender.list.asScala.map(_.getFormattedMessage) should contain(
          s"Received Iconik webhook: ${Json.stringify(event)}"
        )
        verifyZeroInteractions(app.preview, app.previewPublisher)
      } finally {
        logger.detachAppender(appender)
        appender.stop()
      }
  }

  it should "reject an invalid signature or missing credentials" in withApp {
    app =>
      val webhook = FakeRequest(POST, "/api/iconik/webhook")
        .withBody[JsValue](Json.obj("type" -> "test"))
      status(route(app.application, webhook).get) shouldBe UNAUTHORIZED
      status(
        route(
          app.application,
          webhook.withHeaders(
            hmacHeaders("wrong-secret", path = "/api/iconik/webhook"): _*
          )
        ).get
      ) shouldBe UNAUTHORIZED
  }

  it should "reject a non-JSON body after valid authentication" in withApp {
    app =>
      val webhook = FakeRequest(POST, "/api/iconik/webhook")
        .withTextBody("not json")
        .withHeaders(hmacHeaders(path = "/api/iconik/webhook"): _*)

      status(route(app.application, webhook).get) shouldBe BAD_REQUEST
  }

  it should "reject malformed JSON sent with the JSON content type" in withApp {
    app =>
      val webhook = FakeRequest(POST, "/api/iconik/webhook")
        .withTextBody("{broken")
        .withHeaders(
          hmacHeaders(path = "/api/iconik/webhook"): _*
        )
        .withHeaders(CONTENT_TYPE -> "application/json")

      status(route(app.application, webhook).get) shouldBe BAD_REQUEST
  }

  it should "accept valid JSON values without requiring an object" in withApp {
    app =>
      val webhook = FakeRequest(POST, "/api/iconik/webhook")
        .withBody[JsValue](Json.parse("null"))
        .withHeaders(hmacHeaders(path = "/api/iconik/webhook"): _*)

      status(route(app.application, webhook).get) shouldBe OK
  }

  "Iconik mutation endpoints" should "reject requests without side effects when disabled" in {
    val app = new TestComponents(hmacInstant, iconikWebhookEnabled = false)
    running(app.application) {
      List("atom", "upload", "publications", "metadata").foreach { endpoint =>
        val path = s"/api/iconik/assets/asset-123/$endpoint"
        val webhook = FakeRequest(POST, path)
          .withBody[JsValue](
            Json.obj("data" -> Json.obj("asset_id" -> "asset-123"))
          )
          .withHeaders(hmacHeaders(path = path): _*)
        status(route(app.application, webhook).get) shouldBe SERVICE_UNAVAILABLE
      }
      verifyZeroInteractions(
        app.iconikAssetClient,
        app.iconikAssetAtomStore,
        app.iconikPublicationClient,
        app.iconikFileUploader,
        app.preview
      )
    }
  }

  "POST /api/iconik/assets/:id/atom" should "create a mapped atom with a valid HMAC" in withApp {
    app =>
      val asset = IconikAsset("asset-123", "Iconik video")
      val mapping = IconikAssetAtom(
        asset.id,
        UUID.randomUUID().toString,
        hmacInstant.toString
      )
      when(app.iconikAssetClient.getAsset(asset.id, app.iconikCredentials))
        .thenReturn(Future.successful(Right(Some(asset))))
      when(
        app.iconikAssetAtomStore
          .getOrClaim(eqTo(asset.id), any[String], any[String])
      )
        .thenReturn(Right(mapping))
      when(app.preview.getAtom(mapping.atomId)).thenReturn(Left(IDNotFound))
      val path = "/api/iconik/assets/asset-123/atom"
      val webhook = FakeRequest(POST, path)
        .withBody[JsValue](
          Json.obj("data" -> Json.obj("asset_id" -> asset.id))
        )
        .withHeaders(hmacHeaders(path = path): _*)

      val result = route(app.application, webhook).get
      status(result) shouldBe OK
      contentAsJson(result) shouldBe Json.obj(
        "assetId" -> asset.id,
        "atomId" -> mapping.atomId
      )
      val saved = ArgumentCaptor.forClass(classOf[Atom])
      val event = ArgumentCaptor.forClass(classOf[ContentAtomEvent])
      verify(app.preview).createAtom(saved.capture())
      verify(app.previewPublisher).publishAtomEvent(event.capture())
      saved.getValue.id shouldBe mapping.atomId
      val created = MediaAtom
        .fromThrift(saved.getValue, MediaAtomPublishSettings(mapping.atomId))
      created.title shouldBe asset.title
      created.platform shouldBe Some(Platform.Url)
      created.videoPlayerFormat shouldBe Some(VideoPlayerFormat.Default)
      event.getValue.atom shouldBe saved.getValue
      app.assertNoExternalEffects()
  }

  it should "reject missing credentials" in withApp { app =>
    val webhook = FakeRequest(POST, "/api/iconik/assets/asset-123/atom")
      .withBody[JsValue](Json.obj("data" -> Json.obj()))
    status(route(app.application, webhook).get) shouldBe UNAUTHORIZED
  }

  it should "look up the asset from the path without requiring a JSON body" in withApp {
    app =>
      when(app.iconikAssetClient.getAsset("asset-123", app.iconikCredentials))
        .thenReturn(Future.successful(Right(None)))
      val path = "/api/iconik/assets/asset-123/atom"
      val webhook = FakeRequest(POST, path)
        .withTextBody("not json")
        .withHeaders(hmacHeaders(path = path): _*)

      status(route(app.application, webhook).get) shouldBe NOT_FOUND
      verify(app.iconikAssetClient)
        .getAsset("asset-123", app.iconikCredentials)
      verifyZeroInteractions(
        app.iconikAssetAtomStore,
        app.preview,
        app.previewPublisher
      )
  }

  private val uploadPath = "/api/iconik/assets/asset-123/upload"
  private val closedFile =
    IconikFile("file-1", "clip.mp4", 1024L, None, Some("CLOSED"))
  private val uploadAsset =
    IconikAsset("asset-123", "Iconik video", List(closedFile))

  private def uploadRequest =
    FakeRequest(POST, uploadPath)
      .withBody[JsValue](
        Json.obj("data" -> Json.obj("asset_id" -> "asset-123"))
      )
      .withHeaders(hmacHeaders(path = uploadPath): _*)

  private def givenMappedAsset(app: TestComponents): IconikAssetAtom = {
    val mapping = IconikAssetAtom(
      uploadAsset.id,
      UUID.randomUUID().toString,
      hmacInstant.toString
    )
    when(app.iconikAssetClient.getAsset(uploadAsset.id, app.iconikCredentials))
      .thenReturn(Future.successful(Right(Some(uploadAsset))))
    when(
      app.iconikAssetAtomStore.getOrClaim(
        eqTo(uploadAsset.id),
        any[String],
        any[String]
      )
    ).thenReturn(Right(mapping))
    when(app.preview.getAtom(mapping.atomId)).thenReturn(Left(IDNotFound))
    mapping
  }

  private def startUpload(app: TestComponents) =
    app.iconikFileUploader.start(
      any[MediaAtom],
      eqTo(uploadAsset.id),
      eqTo(closedFile),
      any[String]
    )(any[ExecutionContext])

  "POST /api/iconik/assets/:id/upload" should "create the atom and start an upload of the closed file" in withApp {
    app =>
      val mapping = givenMappedAsset(app)
      when(
        app.iconikAssetAtomStore.claimFileUpload(uploadAsset.id, closedFile.id)
      ).thenReturn(Right(true))
      when(startUpload(app)).thenReturn(
        Future.successful(
          Right(StartedIconikUpload("upload-1", 1L, "clip.mp4", 1024L))
        )
      )
      when(
        app.iconikAssetAtomStore
          .recordUploadId(uploadAsset.id, closedFile.id, "upload-1")
      ).thenReturn(Right(()))

      val result = route(app.application, uploadRequest).get
      status(result) shouldBe ACCEPTED
      contentAsJson(result) shouldBe Json.obj(
        "atomId" -> mapping.atomId,
        "uploadId" -> "upload-1",
        "version" -> 1L,
        "filename" -> "clip.mp4",
        "size" -> 1024L
      )
      verify(app.preview).createAtom(any[Atom])
      verify(app.iconikAssetAtomStore)
        .recordUploadId(uploadAsset.id, closedFile.id, "upload-1")
      app.assertNoExternalEffects()
  }

  it should "not upload a file that was already uploaded" in withApp { app =>
    givenMappedAsset(app)
    when(
      app.iconikAssetAtomStore.claimFileUpload(uploadAsset.id, closedFile.id)
    ).thenReturn(Right(false))

    val result = route(app.application, uploadRequest).get
    status(result) shouldBe OK
    verifyZeroInteractions(app.iconikFileUploader)
  }

  it should "release the claim when the upload fails to start" in withApp {
    app =>
      givenMappedAsset(app)
      when(
        app.iconikAssetAtomStore.claimFileUpload(uploadAsset.id, closedFile.id)
      ).thenReturn(Right(true))
      when(startUpload(app))
        .thenReturn(Future.successful(Left("Iconik download failed")))
      when(
        app.iconikAssetAtomStore
          .releaseFileUpload(uploadAsset.id, closedFile.id)
      ).thenReturn(Right(()))

      val result = route(app.application, uploadRequest).get
      status(result) shouldBe BAD_GATEWAY
      verify(app.iconikAssetAtomStore)
        .releaseFileUpload(uploadAsset.id, closedFile.id)
      verify(app.iconikAssetAtomStore, never)
        .recordUploadId(any[String], any[String], any[String])
  }

  private def uploadRequestForFile(fileId: String) =
    FakeRequest(POST, uploadPath)
      .withBody[JsValue](
        Json.obj(
          "data" -> Json.obj(
            "asset_id" -> "asset-123",
            "id" -> fileId,
            "status" -> "CLOSED"
          )
        )
      )
      .withHeaders(hmacHeaders(path = uploadPath): _*)

  it should "upload the webhook's file even if the asset still lists it as open" in withApp {
    app =>
      givenMappedAsset(app)
      when(
        app.iconikAssetClient.getAsset(uploadAsset.id, app.iconikCredentials)
      )
        .thenReturn(
          Future.successful(
            Right(
              Some(
                uploadAsset.copy(files =
                  List(closedFile.copy(status = Some("OPEN")))
                )
              )
            )
          )
        )
      when(
        app.iconikFileClient
          .getFile(uploadAsset.id, closedFile.id, app.iconikCredentials)
      ).thenReturn(Future.successful(Right(Some(closedFile))))
      when(
        app.iconikAssetAtomStore.claimFileUpload(uploadAsset.id, closedFile.id)
      ).thenReturn(Right(true))
      when(startUpload(app)).thenReturn(
        Future.successful(
          Right(StartedIconikUpload("upload-1", 1L, "clip.mp4", 1024L))
        )
      )
      when(
        app.iconikAssetAtomStore
          .recordUploadId(uploadAsset.id, closedFile.id, "upload-1")
      ).thenReturn(Right(()))

      val result =
        route(app.application, uploadRequestForFile(closedFile.id)).get
      status(result) shouldBe ACCEPTED
  }

  it should "return 503 so the webhook is retried when the file isn't closed yet" in withApp {
    app =>
      givenMappedAsset(app)
      when(
        app.iconikFileClient
          .getFile(uploadAsset.id, closedFile.id, app.iconikCredentials)
      ).thenReturn(
        Future.successful(Right(Some(closedFile.copy(status = Some("OPEN")))))
      )

      status(
        route(app.application, uploadRequestForFile(closedFile.id)).get
      ) shouldBe SERVICE_UNAVAILABLE
      verify(app.iconikAssetAtomStore, never)
        .claimFileUpload(any[String], any[String])
      verifyZeroInteractions(app.iconikFileUploader)
  }

  it should "ignore assets without a closed file" in withApp { app =>
    val openFile = closedFile.copy(status = Some("OPEN"))
    when(app.iconikAssetClient.getAsset(uploadAsset.id, app.iconikCredentials))
      .thenReturn(
        Future.successful(Right(Some(uploadAsset.copy(files = List(openFile)))))
      )

    val result = route(app.application, uploadRequest).get
    status(result) shouldBe OK
    verifyZeroInteractions(
      app.iconikAssetAtomStore,
      app.iconikFileUploader,
      app.preview
    )
  }

  it should "return 502 when Iconik can't be reached" in withApp { app =>
    when(app.iconikAssetClient.getAsset(uploadAsset.id, app.iconikCredentials))
      .thenReturn(
        Future.successful(Left(IconikRequestFailure("boom", None)))
      )

    status(route(app.application, uploadRequest).get) shouldBe BAD_GATEWAY
    verifyZeroInteractions(app.iconikAssetAtomStore, app.iconikFileUploader)
  }

  private val publishPath = "/api/iconik/assets/asset-123/publications"
  private val publication =
    IconikPublication(
      "post-1",
      Some("tiktok"),
      Some("guardian"),
      Some("2026-12-09T10:00:00Z"),
      Some("PUBLISHED")
    )

  private def publishRequest =
    FakeRequest(POST, publishPath)
      .withBody[JsValue](
        Json.obj(
          "data" -> Json.obj("asset_id" -> "asset-123", "id" -> "post-1")
        )
      )
      .withHeaders(hmacHeaders(path = publishPath): _*)

  private def getPublications(app: TestComponents) =
    app.iconikPublicationClient.getPublications(
      "asset-123",
      app.iconikCredentials
    )

  private def givenPublish(app: TestComponents): IconikAssetAtom = {
    val mapping = givenMappedAsset(app)
    when(getPublications(app))
      .thenReturn(Future.successful(Right(List(publication))))
    when(
      app.iconikAssetAtomStore
        .recordPublications(uploadAsset.id, List(publication))
    ).thenReturn(Right(true))
    mapping
  }

  "POST /api/iconik/assets/:id/publications" should "create an atom, link it, upload the source file and store publications" in withApp {
    app =>
      val mapping = givenPublish(app)
      when(
        app.iconikAssetAtomStore.claimFileUpload(uploadAsset.id, closedFile.id)
      ).thenReturn(Right(true))
      when(startUpload(app)).thenReturn(
        Future.successful(
          Right(StartedIconikUpload("upload-1", 1L, "clip.mp4", 1024L))
        )
      )
      when(
        app.iconikAssetAtomStore
          .recordUploadId(uploadAsset.id, closedFile.id, "upload-1")
      ).thenReturn(Right(()))

      val result = route(app.application, publishRequest).get
      status(result) shouldBe OK
      contentAsJson(result) shouldBe Json.obj("publications" -> 1)
      verify(app.preview).createAtom(any[Atom])
      verify(app.iconikAssetClient).setExternalReference(
        uploadAsset.id,
        mapping.atomId,
        s"https://mam.example.test/videos/${mapping.atomId}",
        app.iconikCredentials
      )
      verify(app.iconikAssetAtomStore)
        .recordPublications("asset-123", List(publication))
      verify(app.iconikAssetAtomStore)
        .recordUploadId(uploadAsset.id, closedFile.id, "upload-1")
      verifyZeroInteractions(app.iconikFileClient)
  }

  it should "not start a duplicate upload for an already claimed file" in withApp {
    app =>
      val mapping = givenPublish(app)
      when(
        app.iconikAssetAtomStore.claimFileUpload(uploadAsset.id, closedFile.id)
      ).thenReturn(Right(false))
      val atom =
        existingAtom.copy(id = mapping.atomId, title = uploadAsset.title)
      when(app.preview.getAtom(mapping.atomId)).thenReturn(Right(atom.asThrift))

      status(route(app.application, publishRequest).get) shouldBe OK
      verifyZeroInteractions(app.iconikFileUploader)
      verify(app.preview, never).createAtom(any[Atom])
  }

  it should "sync metadata that arrived before publication" in withApp { app =>
    givenPublish(app)
    val asset = metadataAsset.copy(files = List(closedFile))
    givenExistingAtom(app, asset, existingAtom, Some("clip.mp4"))
    when(
      app.iconikAssetAtomStore
        .getOrClaim(eqTo(asset.id), any[String], any[String])
    ).thenReturn(
      Right(
        IconikAssetAtom(
          asset.id,
          existingAtom.id,
          hmacInstant.toString,
          syncedTitle = Some("clip.mp4")
        )
      )
    )
    when(
      app.iconikAssetAtomStore.claimFileUpload(asset.id, closedFile.id)
    ).thenReturn(Right(false))

    status(route(app.application, publishRequest).get) shouldBe OK
    val saved = ArgumentCaptor.forClass(classOf[Atom])
    verify(app.preview).updateAtom(saved.capture())
    val updated = MediaAtom
      .fromThrift(saved.getValue, MediaAtomPublishSettings(existingAtom.id))
    updated.title shouldBe asset.title
    updated.duration shouldBe Some(40L)
  }

  it should "retry when no source file is closed" in withApp { app =>
    givenPublish(app)
    when(app.iconikAssetClient.getAsset(uploadAsset.id, app.iconikCredentials))
      .thenReturn(
        Future.successful(
          Right(
            Some(
              uploadAsset.copy(files =
                List(closedFile.copy(status = Some("OPEN")))
              )
            )
          )
        )
      )

    status(
      route(app.application, publishRequest).get
    ) shouldBe SERVICE_UNAVAILABLE
    verify(app.iconikAssetAtomStore, never)
      .claimFileUpload(any[String], any[String])
    verifyZeroInteractions(app.iconikFileUploader)
  }

  it should "retry when the atom mapping is missing while recording publications" in withApp {
    app =>
      givenPublish(app)
      when(
        app.iconikAssetAtomStore
          .recordPublications("asset-123", List(publication))
      ).thenReturn(Right(false))

      status(
        route(app.application, publishRequest).get
      ) shouldBe SERVICE_UNAVAILABLE
      verifyZeroInteractions(app.iconikFileUploader)
  }

  it should "retry when linking the atom fails" in withApp { app =>
    givenPublish(app)
    when(
      app.iconikAssetClient.setExternalReference(
        any[String],
        any[String],
        any[String],
        any[IconikCredentials]
      )
    ).thenReturn(Future.successful(Left(IconikRequestFailure("boom"))))

    status(route(app.application, publishRequest).get) shouldBe BAD_GATEWAY
    verifyZeroInteractions(app.iconikPublicationClient, app.iconikFileUploader)
  }

  it should "return 502 without uploading when fetching publications fails" in withApp {
    app =>
      givenPublish(app)
      when(getPublications(app)).thenReturn(
        Future.successful(Left(IconikRequestFailure("boom", None)))
      )

      status(route(app.application, publishRequest).get) shouldBe BAD_GATEWAY
      verify(app.iconikAssetAtomStore, never)
        .recordPublications(any[String], any[List[IconikPublication]])
      verifyZeroInteractions(app.iconikFileUploader)
  }

  it should "release the file claim and retry when starting the upload fails" in withApp {
    app =>
      givenPublish(app)
      when(
        app.iconikAssetAtomStore.claimFileUpload(uploadAsset.id, closedFile.id)
      ).thenReturn(Right(true))
      when(startUpload(app))
        .thenReturn(Future.successful(Left("Iconik download failed")))
      when(
        app.iconikAssetAtomStore.releaseFileUpload(
          uploadAsset.id,
          closedFile.id
        )
      ).thenReturn(Right(()))

      status(route(app.application, publishRequest).get) shouldBe BAD_GATEWAY
      verify(app.iconikAssetAtomStore)
        .releaseFileUpload(uploadAsset.id, closedFile.id)
  }

  it should "reject missing credentials" in withApp { app =>
    val webhook = FakeRequest(POST, publishPath)
      .withBody[JsValue](Json.obj("data" -> Json.obj()))
    status(route(app.application, webhook).get) shouldBe UNAUTHORIZED
    verifyZeroInteractions(app.iconikPublicationClient)
  }

  private def atomPublicationsRequest(app: TestComponents) =
    app
      .browserRequest()
      .withMethod(GET)
      .withTarget(
        RequestTarget(
          "/api/atoms/atom-1/iconik-publications",
          "/api/atoms/atom-1/iconik-publications",
          Map.empty
        )
      )

  "GET /api/atoms/:id/iconik-publications" should "return the stored publications of the atom's asset" in withApp {
    app =>
      when(app.iconikAssetAtomStore.getByAtomId("atom-1")).thenReturn(
        Right(
          Some(
            IconikAssetAtom(
              "asset-123",
              "atom-1",
              hmacInstant.toString,
              publications = Some(List(publication)),
              publicationsUpdatedAt = Some("2026-12-09T10:01:00Z")
            )
          )
        )
      )

      val result = route(app.application, atomPublicationsRequest(app)).get
      status(result) shouldBe OK
      contentAsJson(result) shouldBe Json.obj(
        "publications" -> Json.toJson(List(publication)),
        "updatedAt" -> "2026-12-09T10:01:00Z"
      )
  }

  it should "return no publications for atoms without an Iconik asset" in withApp {
    app =>
      when(app.iconikAssetAtomStore.getByAtomId("atom-1"))
        .thenReturn(Right(None))

      val result = route(app.application, atomPublicationsRequest(app)).get
      status(result) shouldBe OK
      contentAsJson(result) shouldBe Json.obj(
        "publications" -> Json.arr(),
        "updatedAt" -> JsNull
      )
  }

  private def givenCreatableAsset(
      app: TestComponents,
      asset: IconikAsset
  ): IconikAssetAtom = {
    val mapping =
      IconikAssetAtom(asset.id, "atom-1", hmacInstant.toString)
    when(app.iconikAssetClient.getAsset(asset.id, app.iconikCredentials))
      .thenReturn(Future.successful(Right(Some(asset))))
    when(
      app.iconikAssetAtomStore
        .getOrClaim(eqTo(asset.id), any[String], any[String])
    )
      .thenReturn(Right(mapping))
    when(app.preview.getAtom(mapping.atomId)).thenReturn(Left(IDNotFound))
    mapping
  }

  private def createRequest(assetId: String) = {
    val path = s"/api/iconik/assets/$assetId/atom"
    FakeRequest(POST, path)
      .withBody[JsValue](Json.obj("data" -> Json.obj("asset_id" -> assetId)))
      .withHeaders(hmacHeaders(path = path): _*)
  }

  "Linking an Iconik asset to its atom" should "set the asset's external reference on create" in withApp {
    app =>
      givenCreatableAsset(app, IconikAsset("asset-123", "Iconik video"))

      status(route(app.application, createRequest("asset-123")).get) shouldBe OK
      verify(app.iconikAssetClient).setExternalReference(
        "asset-123",
        "atom-1",
        "https://mam.example.test/videos/atom-1",
        app.iconikCredentials
      )
  }

  it should "not write to Iconik when the asset already points at the atom" in withApp {
    app =>
      givenCreatableAsset(
        app,
        IconikAsset("asset-123", "Iconik video", externalId = Some("atom-1"))
      )

      status(route(app.application, createRequest("asset-123")).get) shouldBe OK
      verify(app.iconikAssetClient, never).setExternalReference(
        any[String],
        any[String],
        any[String],
        any[IconikCredentials]
      )
  }

  it should "fail the create webhook so it is retried when linking fails" in withApp {
    app =>
      givenCreatableAsset(app, IconikAsset("asset-123", "Iconik video"))
      when(
        app.iconikAssetClient.setExternalReference(
          any[String],
          any[String],
          any[String],
          any[IconikCredentials]
        )
      ).thenReturn(Future.successful(Left(IconikRequestFailure("boom"))))

      status(
        route(app.application, createRequest("asset-123")).get
      ) shouldBe BAD_GATEWAY
  }

  it should "still upload the file when linking fails" in withApp { app =>
    givenMappedAsset(app)
    when(
      app.iconikAssetClient.setExternalReference(
        any[String],
        any[String],
        any[String],
        any[IconikCredentials]
      )
    ).thenReturn(Future.successful(Left(IconikRequestFailure("boom"))))
    when(
      app.iconikAssetAtomStore.claimFileUpload(uploadAsset.id, closedFile.id)
    ).thenReturn(Right(false))

    status(route(app.application, uploadRequest).get) shouldBe OK
    verify(app.iconikAssetClient).setExternalReference(
      eqTo(uploadAsset.id),
      any[String],
      any[String],
      eqTo(app.iconikCredentials)
    )
  }

  private def atomIconikAssetRequest(app: TestComponents) =
    app
      .browserRequest()
      .withMethod(GET)
      .withTarget(
        RequestTarget(
          "/api/atoms/atom-1/iconik-asset",
          "/api/atoms/atom-1/iconik-asset",
          Map.empty
        )
      )

  "GET /api/atoms/:id/iconik-asset" should "return the atom's Iconik asset link" in withApp {
    app =>
      when(app.iconikAssetAtomStore.getByAtomId("atom-1")).thenReturn(
        Right(
          Some(IconikAssetAtom("asset-123", "atom-1", hmacInstant.toString))
        )
      )

      val result = route(app.application, atomIconikAssetRequest(app)).get
      status(result) shouldBe OK
      contentAsJson(result) shouldBe Json.obj(
        "assetId" -> "asset-123",
        "url" -> "https://app.iconik.io/asset/asset-123"
      )
  }

  it should "return 404 for atoms without an Iconik asset" in withApp { app =>
    when(app.iconikAssetAtomStore.getByAtomId("atom-1"))
      .thenReturn(Right(None))

    status(
      route(app.application, atomIconikAssetRequest(app)).get
    ) shouldBe NOT_FOUND
  }

  it should "create the atom with the asset title recorded on the mapping" in withApp {
    app =>
      val asset = IconikAsset("asset-123", "Editorial title")
      val mapping = givenCreatableAsset(app, asset)
      when(
        app.iconikAssetAtomStore
          .getOrClaim(eqTo(asset.id), any[String], eqTo("Editorial title"))
      ).thenReturn(Right(mapping.copy(syncedTitle = Some("Editorial title"))))

      status(route(app.application, createRequest(asset.id)).get) shouldBe OK
      val saved = ArgumentCaptor.forClass(classOf[Atom])
      verify(app.preview).createAtom(saved.capture())
      MediaAtom
        .fromThrift(saved.getValue, MediaAtomPublishSettings("atom-1"))
        .title shouldBe "Editorial title"
  }

  private val metadataPath = "/api/iconik/assets/asset-123/metadata"

  private def metadataRequest =
    FakeRequest(POST, metadataPath)
      .withBody[JsValue](
        Json.obj("data" -> Json.obj("asset_id" -> "asset-123"))
      )
      .withHeaders(hmacHeaders(path = metadataPath): _*)

  private def givenExistingAtom(
      app: TestComponents,
      asset: IconikAsset,
      atom: MediaAtom,
      syncedTitle: Option[String]
  ): Unit = {
    val mapping = IconikAssetAtom(
      asset.id,
      atom.id,
      hmacInstant.toString,
      syncedTitle = syncedTitle
    )
    val publishSettingsStore = mock[MediaAtomPublishSettingsStore]
    when(app.iconikAssetClient.getAsset(asset.id, app.iconikCredentials))
      .thenReturn(Future.successful(Right(Some(asset))))
    when(
      app.iconikAssetClient.getMetadataTitle(asset.id, app.iconikCredentials)
    )
      .thenReturn(Future.successful(Right(Some("View title"))))
    when(app.iconikAssetAtomStore.getByAssetId(asset.id))
      .thenReturn(Right(Some(mapping)))
    when(app.preview.getAtom(atom.id)).thenReturn(Right(atom.asThrift))
    when(app.preview.updateAtom(any[Atom]))
      .thenAnswer((updated: Atom) => Right(updated))
    when(app.stores.mediaAtomPublishSettingsStore)
      .thenReturn(publishSettingsStore)
    when(publishSettingsStore.get(atom.id))
      .thenReturn(MediaAtomPublishSettings(atom.id))
    when(
      app.iconikAssetAtomStore.recordSyncedTitle(any[String], any[String])
    ).thenReturn(Right(()))
  }

  private val metadataAsset = IconikAsset(
    "asset-123",
    "Editorial title",
    externalId = Some("atom-1"),
    durationMillis = Some(40000L)
  )
  private val existingAtom = TestHelpers.emptyAppMediaAtom.copy(
    id = "atom-1",
    title = "clip.mp4",
    publishSettings = MediaAtomPublishSettings("atom-1")
  )

  "POST /api/iconik/assets/:id/metadata" should "fill in the atom's title and duration" in withApp {
    app =>
      givenExistingAtom(app, metadataAsset, existingAtom, Some("clip.mp4"))

      val result = route(app.application, metadataRequest).get
      status(result) shouldBe OK
      val saved = ArgumentCaptor.forClass(classOf[Atom])
      verify(app.preview).updateAtom(saved.capture())
      val updated = MediaAtom
        .fromThrift(saved.getValue, MediaAtomPublishSettings("atom-1"))
      updated.title shouldBe "View title"
      updated.duration shouldBe Some(40L)
      verify(app.iconikAssetAtomStore)
        .recordSyncedTitle("asset-123", "View title")
      verify(app.preview, never).createAtom(any[Atom])
  }

  it should "not create an atom for an asset that has not been published" in withApp {
    app =>
      when(
        app.iconikAssetClient.getAsset(metadataAsset.id, app.iconikCredentials)
      )
        .thenReturn(Future.successful(Right(Some(metadataAsset))))
      when(app.iconikAssetAtomStore.getByAssetId(metadataAsset.id))
        .thenReturn(Right(None))

      status(route(app.application, metadataRequest).get) shouldBe OK
      verify(app.iconikAssetAtomStore, never)
        .getOrClaim(any[String], any[String], any[String])
      verify(app.preview, never).createAtom(any[Atom])
  }

  it should "retry when the mapped atom is not available yet" in withApp {
    app =>
      givenExistingAtom(app, metadataAsset, existingAtom, Some("clip.mp4"))
      when(app.preview.getAtom(existingAtom.id)).thenReturn(Left(IDNotFound))

      status(
        route(app.application, metadataRequest).get
      ) shouldBe SERVICE_UNAVAILABLE
      verify(app.preview, never).createAtom(any[Atom])
  }

  it should "not overwrite a title edited in MAM" in withApp { app =>
    givenExistingAtom(
      app,
      metadataAsset,
      existingAtom.copy(title = "Edited in MAM", duration = Some(40L)),
      Some("clip.mp4")
    )

    val result = route(app.application, metadataRequest).get
    status(result) shouldBe OK
    contentAsJson(result) shouldBe Json.obj("status" -> "no changes")
    verify(app.preview, never).updateAtom(any[Atom])
    verify(app.iconikAssetAtomStore, never)
      .recordSyncedTitle(any[String], any[String])
  }

  it should "keep the title and sync duration when the view has no title" in withApp {
    app =>
      givenExistingAtom(app, metadataAsset, existingAtom, Some("clip.mp4"))
      when(
        app.iconikAssetClient.getMetadataTitle(
          metadataAsset.id,
          app.iconikCredentials
        )
      ).thenReturn(Future.successful(Right(None)))

      status(route(app.application, metadataRequest).get) shouldBe OK
      val saved = ArgumentCaptor.forClass(classOf[Atom])
      verify(app.preview).updateAtom(saved.capture())
      val updated = MediaAtom
        .fromThrift(saved.getValue, MediaAtomPublishSettings(existingAtom.id))
      updated.title shouldBe "clip.mp4"
      updated.duration shouldBe Some(40L)
      verify(app.iconikAssetAtomStore, never)
        .recordSyncedTitle(any[String], any[String])
  }

  it should "preserve the last synced title when only the duration changes" in withApp {
    app =>
      givenExistingAtom(
        app,
        metadataAsset,
        existingAtom.copy(title = "Edited in MAM"),
        Some("clip.mp4")
      )

      status(route(app.application, metadataRequest).get) shouldBe OK
      val saved = ArgumentCaptor.forClass(classOf[Atom])
      verify(app.preview).updateAtom(saved.capture())
      val updated = MediaAtom
        .fromThrift(saved.getValue, MediaAtomPublishSettings(existingAtom.id))
      updated.title shouldBe "Edited in MAM"
      updated.duration shouldBe Some(40L)
      verify(app.iconikAssetAtomStore, never)
        .recordSyncedTitle(any[String], any[String])
  }

  it should "retry without updating the atom when the metadata request fails" in withApp {
    app =>
      givenExistingAtom(app, metadataAsset, existingAtom, Some("clip.mp4"))
      when(
        app.iconikAssetClient.getMetadataTitle(
          metadataAsset.id,
          app.iconikCredentials
        )
      ).thenReturn(Future.successful(Left(IconikRequestFailure("boom"))))

      status(route(app.application, metadataRequest).get) shouldBe BAD_GATEWAY
      verify(app.preview, never).updateAtom(any[Atom])
  }

  it should "return 409 so the webhook is retried on a version conflict" in withApp {
    app =>
      givenExistingAtom(app, metadataAsset, existingAtom, Some("clip.mp4"))
      when(app.preview.updateAtom(any[Atom]))
        .thenReturn(Left(VersionConflictError(1L)))

      status(route(app.application, metadataRequest).get) shouldBe CONFLICT
      verify(app.iconikAssetAtomStore, never)
        .recordSyncedTitle(any[String], any[String])
  }

  it should "return 502 when Iconik can't be reached" in withApp { app =>
    when(app.iconikAssetClient.getAsset("asset-123", app.iconikCredentials))
      .thenReturn(Future.successful(Left(IconikRequestFailure("boom", None))))

    status(route(app.application, metadataRequest).get) shouldBe BAD_GATEWAY
    verifyZeroInteractions(app.iconikAssetAtomStore)
  }

  it should "reject missing credentials" in withApp { app =>
    val webhook = FakeRequest(POST, metadataPath)
      .withBody[JsValue](Json.obj("data" -> Json.obj()))
    status(route(app.application, webhook).get) shouldBe UNAUTHORIZED
    verifyZeroInteractions(app.iconikAssetClient)
  }
}
