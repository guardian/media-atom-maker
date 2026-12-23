package controllers

import com.gu.atom.data.{IDConflictError, IDNotFound, PreviewDynamoDataStoreV2}
import com.gu.atom.publish.AtomPublisher
import com.gu.contentatom.thrift.Atom
import com.gu.media.util.MediaAtomImplicits._
import com.gu.media.{MediaAtomMakerPermissionsProvider, TestHelpers}
import com.gu.media.iconik.{
  IconikAsset,
  IconikAssetAtom,
  IconikAssetAtomStore,
  IconikAssetClient,
  IconikCredentials,
  IconikFile,
  IconikPublicationClient,
  IconikRequestFailure,
  IconikSyncService
}
import com.gu.media.model.MediaAtom
import com.gu.pandomainauth.PanDomainAuthSettingsRefresher
import com.gu.pandomainauth.model.{
  CookieSettings,
  OAuthSettings,
  PanDomainAuthSettings
}
import com.gu.pandomainauth.service.{CryptoConf, KeyPair}
import com.typesafe.config.ConfigFactory
import data.DataStores
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.{any, eq => eqTo}
import org.mockito.MockitoSugar.{
  mock,
  never,
  times,
  verify,
  verifyZeroInteractions,
  when
}
import org.scanamo.{DynamoReadError, MissingProperty}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import play.api.Configuration
import play.api.libs.json.Json
import play.api.libs.ws.WSClient
import play.api.mvc.ControllerComponents
import play.api.test.{FakeRequest, Helpers}
import play.api.test.Helpers._
import com.gu.pandomainauth.model.{User => PandaUser}
import util.{
  AWSConfig,
  IconikFileUploader,
  IconikThumbnailUploader,
  StartedIconikUpload
}

import java.nio.charset.StandardCharsets.UTF_8
import java.security.KeyPairGenerator
import java.time.{Clock, Instant, ZoneOffset}
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Success

class IconikFileControllerTest extends AnyFlatSpec with Matchers {
  private val instant = Instant.parse("2026-09-20T15:00:00Z")
  private val date = "Sun, 20 Sep 2026 15:00:00 GMT"
  private val path = "/api/iconik/assets/asset-123/file"
  private val atomPath = "/api/iconik/assets/asset-123/atom"
  private val secret = "test-secret"
  private val file =
    IconikFile("file-1", "clip.mp4", 1024L, None, Some("CLOSED"))
  private val asset = IconikAsset("asset-123", "Iconik video", List(file))
  private val mapping = IconikAssetAtom(asset.id, "atom-1", instant.toString)
  private val atom = TestHelpers.emptyAppMediaAtom.copy(id = mapping.atomId)

  private class Fixture(enabled: Boolean = true) {
    val components = Helpers.stubControllerComponents()
    val stores = mock[DataStores]
    val preview = mock[PreviewDynamoDataStoreV2]
    val previewPublisher = mock[AtomPublisher]
    val mappings = mock[IconikAssetAtomStore]
    val assetClient = mock[IconikAssetClient]
    val uploader = mock[IconikFileUploader]
    val thumbnailUploader = mock[IconikThumbnailUploader]
    val credentials = IconikCredentials("test-app-id", "test-token")
    val settings = mock[PanDomainAuthSettingsRefresher]
    val keys = KeyPairGenerator.getInstance("RSA").generateKeyPair()

    when(settings.system).thenReturn("video")
    when(settings.domain).thenReturn("example.test")
    when(settings.settings).thenReturn(
      PanDomainAuthSettings(
        CryptoConf.SigningAndVerification(
          KeyPair(keys.getPublic, keys.getPrivate),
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
    when(stores.preview).thenReturn(preview)
    when(stores.previewPublisher).thenReturn(previewPublisher)
    when(stores.iconikAssetAtomStore).thenReturn(mappings)
    when(assetClient.getAsset(asset.id, credentials))
      .thenReturn(Future.successful(Right(Some(asset))))
    when(mappings.getByAssetId(asset.id)).thenReturn(Right(Some(mapping)))
    when(preview.getAtom(mapping.atomId)).thenReturn(Right(atom.asThrift))

    val auth = new PanDomainAuthActions {
      override protected val clock: Clock = Clock.fixed(instant, ZoneOffset.UTC)
      override def conf: Configuration = Configuration(
        "secret" -> IconikFileControllerTest.this.secret,
        "host" -> "example.test"
      )
      override def wsClient: WSClient = mock[WSClient]
      override def controllerComponents: ControllerComponents = components
      override val panDomainSettings: PanDomainAuthSettingsRefresher = settings
      override val permissionsProvider: MediaAtomMakerPermissionsProvider =
        mock[MediaAtomMakerPermissionsProvider]
    }

    val controller = new IconikController(
      ConfigFactory.parseString(
        s"""
           |iconik.socials.intergration.enabled = $enabled
           |host = "example.test"
           |""".stripMargin
      ),
      mock[AWSConfig],
      auth,
      stores,
      mock[IconikSyncService[DynamoReadError]],
      assetClient,
      mock[IconikPublicationClient],
      credentials,
      uploader,
      thumbnailUploader,
      components
    )

    def requestFor(requestPath: String) = {
      val mac = Mac.getInstance("HmacSHA256")
      mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"))
      val token = Base64.getEncoder.encodeToString(
        mac.doFinal(s"$date\n$requestPath".getBytes(UTF_8))
      )
      FakeRequest(PUT, requestPath).withHeaders(
        "X-Gu-Tools-HMAC-Date" -> date,
        "X-Gu-Tools-HMAC-Token" -> s"HMAC $token",
        "X-Gu-Tools-Service-Name" -> "test-webhook"
      )
    }

    def upload =
      uploader.start(any[MediaAtom], eqTo(asset.id), eqTo(file), any[String])(
        any[ExecutionContext]
      )

    def call = controller.createOrUpdateFile(asset.id).apply(requestFor(path))

    def callAtom =
      controller.createOrUpdateAtom(asset.id).apply(requestFor(atomPath))
  }

  "createOrUpdateFile" should "start an upload once for repeated requests" in {
    val f = new Fixture()
    when(f.mappings.claimFileUpload(asset.id, file.id))
      .thenReturn(Right(true), Right(false))
    when(f.upload).thenReturn(
      Future.successful(
        Right(StartedIconikUpload("upload-1", 1L, file.name, file.size))
      )
    )
    when(f.mappings.recordUploadId(asset.id, file.id, "upload-1"))
      .thenReturn(Right(()))
    when(f.thumbnailUploader.start(any[MediaAtom], eqTo(asset), any[PandaUser]))
      .thenReturn(Future.successful(Right(())))

    val first = f.call
    status(first) shouldBe ACCEPTED
    (contentAsJson(first) \ "atomId").as[String] shouldBe mapping.atomId
    (contentAsJson(first) \ "thumbnail" \ "uploaded").as[Boolean] shouldBe true
    status(f.call) shouldBe OK
    verify(f.mappings).recordUploadId(asset.id, file.id, "upload-1")
    verify(f.uploader).start(
      any[MediaAtom],
      eqTo(asset.id),
      eqTo(file),
      any[String]
    )(any[ExecutionContext])
    verify(f.thumbnailUploader).start(
      any[MediaAtom],
      eqTo(asset),
      any[PandaUser]
    )
  }

  it should "report a thumbnail failure without failing the upload" in {
    val f = new Fixture()
    when(f.mappings.claimFileUpload(asset.id, file.id)).thenReturn(Right(true))
    when(f.upload).thenReturn(
      Future.successful(
        Right(StartedIconikUpload("upload-1", 1L, file.name, file.size))
      )
    )
    when(f.mappings.recordUploadId(asset.id, file.id, "upload-1"))
      .thenReturn(Right(()))
    when(f.thumbnailUploader.start(any[MediaAtom], eqTo(asset), any[PandaUser]))
      .thenReturn(Future.successful(Left("HTTP 403")))

    val result = f.call
    status(result) shouldBe ACCEPTED
    (contentAsJson(result) \ "uploadId").as[String] shouldBe "upload-1"
    (contentAsJson(result) \ "thumbnail").get shouldBe
      Json.obj("uploaded" -> false, "error" -> "HTTP 403")
  }

  it should "release the claim when starting the upload fails" in {
    val f = new Fixture()
    when(f.mappings.claimFileUpload(asset.id, file.id)).thenReturn(Right(true))
    when(f.upload).thenReturn(Future.successful(Left("download failed")))
    when(f.mappings.releaseFileUpload(asset.id, file.id)).thenReturn(Right(()))

    status(f.call) shouldBe BAD_GATEWAY
    verify(f.mappings).releaseFileUpload(asset.id, file.id)
    verifyZeroInteractions(f.thumbnailUploader)
    verify(f.mappings, never).recordUploadId(
      any[String],
      any[String],
      any[String]
    )
  }

  it should "retry when no source file is closed" in {
    val f = new Fixture()
    when(f.assetClient.getAsset(asset.id, f.credentials))
      .thenReturn(
        Future.successful(
          Right(
            Some(asset.copy(files = List(file.copy(status = Some("OPEN")))))
          )
        )
      )

    status(f.call) shouldBe SERVICE_UNAVAILABLE
    verify(f.mappings, never).claimFileUpload(any[String], any[String])
    verifyZeroInteractions(f.uploader)
  }

  it should "return not found without claiming a mapping when the asset has no atom" in {
    val f = new Fixture()
    when(f.mappings.getByAssetId(asset.id)).thenReturn(Right(None))

    status(f.call) shouldBe NOT_FOUND
    verify(f.mappings, never).getOrClaim(any[String], any[String])
    verify(f.preview, never).getAtom(any[String])
    verifyZeroInteractions(f.uploader)
  }

  it should "return not found without creating an atom when the mapping has no atom" in {
    val f = new Fixture()
    when(f.preview.getAtom(mapping.atomId)).thenReturn(Left(IDNotFound))

    status(f.call) shouldBe NOT_FOUND
    verify(f.mappings, never).getOrClaim(any[String], any[String])
    verify(f.preview, never).createAtom(any())
    verifyZeroInteractions(f.uploader)
  }

  it should "return unavailable if the asset-to-atom mapping cannot be read" in {
    val f = new Fixture()
    when(f.mappings.getByAssetId(asset.id)).thenReturn(Left(MissingProperty))

    status(f.call) shouldBe SERVICE_UNAVAILABLE
    verify(f.mappings, never).getOrClaim(any[String], any[String])
    verify(f.preview, never).getAtom(any[String])
    verifyZeroInteractions(f.uploader)
  }

  it should "return unavailable if the atom lookup fails" in {
    val f = new Fixture()
    when(f.preview.getAtom(mapping.atomId)).thenReturn(Left(IDConflictError))

    status(f.call) shouldBe SERVICE_UNAVAILABLE
    verify(f.mappings, never).getOrClaim(any[String], any[String])
    verify(f.preview, never).createAtom(any())
    verifyZeroInteractions(f.uploader)
  }

  it should "not upload when webhook processing is disabled" in {
    val f = new Fixture(enabled = false)
    status(f.call) shouldBe SERVICE_UNAVAILABLE
    verifyZeroInteractions(f.assetClient, f.mappings, f.uploader)
  }

  it should "require HMAC authentication" in {
    val f = new Fixture()
    status(
      f.controller.createOrUpdateFile(asset.id).apply(FakeRequest(PUT, path))
    ) shouldBe UNAUTHORIZED
    verifyZeroInteractions(f.assetClient, f.mappings, f.uploader)
  }

  "createOrUpdateAtom" should "write the URL of an existing atom to Iconik" in {
    val f = new Fixture()
    val atomUrl = "https://example.test/videos/atom-1"
    when(f.mappings.getOrClaim(eqTo(asset.id), any[String]))
      .thenReturn(Right(mapping))
    when(f.assetClient.setAssetAtomUrl(asset.id, atomUrl, f.credentials))
      .thenReturn(Future.successful(Right(())))

    val result = f.callAtom
    status(result) shouldBe OK
    (contentAsJson(result) \ "atomId").as[String] shouldBe mapping.atomId
    verify(f.assetClient).setAssetAtomUrl(asset.id, atomUrl, f.credentials)
  }

  it should "write the URL after creating an atom" in {
    val f = new Fixture()
    val atomUrl = "https://example.test/videos/atom-1"
    when(f.mappings.getOrClaim(eqTo(asset.id), any[String]))
      .thenReturn(Right(mapping))
    when(f.preview.getAtom(mapping.atomId)).thenReturn(Left(IDNotFound))
    when(f.preview.createAtom(any())).thenReturn(Right(atom.asThrift))
    when(f.previewPublisher.publishAtomEvent(any())).thenReturn(Success(()))
    when(f.assetClient.setAssetAtomUrl(asset.id, atomUrl, f.credentials))
      .thenReturn(Future.successful(Right(())))

    status(f.callAtom) shouldBe OK
    verify(f.preview).createAtom(any())
    verify(f.assetClient).setAssetAtomUrl(asset.id, atomUrl, f.credentials)
  }

  it should "create the atom with the zype title and description of the asset" in {
    val f = new Fixture()
    val withMetadata = asset.copy(metadata =
      Map(
        "zype_title" -> List("Zype title"),
        "zype_description" -> List("Zype description")
      )
    )
    when(f.assetClient.getAsset(asset.id, f.credentials))
      .thenReturn(Future.successful(Right(Some(withMetadata))))
    when(f.mappings.getOrClaim(eqTo(asset.id), any[String]))
      .thenReturn(Right(mapping))
    when(f.preview.getAtom(mapping.atomId)).thenReturn(Left(IDNotFound))
    when(f.preview.createAtom(any())).thenReturn(Right(atom.asThrift))
    when(f.previewPublisher.publishAtomEvent(any())).thenReturn(Success(()))
    when(f.assetClient.setAssetAtomUrl(eqTo(asset.id), any[String], any()))
      .thenReturn(Future.successful(Right(())))

    status(f.callAtom) shouldBe OK

    val created = ArgumentCaptor.forClass(classOf[Atom])
    verify(f.preview).createAtom(created.capture())
    val media = created.getValue.tdata
    media.title shouldBe "Zype title"
    media.description shouldBe Some("Zype description")
  }

  it should "fall back to the asset title when it has no zype metadata" in {
    val f = new Fixture()
    when(f.mappings.getOrClaim(eqTo(asset.id), any[String]))
      .thenReturn(Right(mapping))
    when(f.preview.getAtom(mapping.atomId)).thenReturn(Left(IDNotFound))
    when(f.preview.createAtom(any())).thenReturn(Right(atom.asThrift))
    when(f.previewPublisher.publishAtomEvent(any())).thenReturn(Success(()))
    when(f.assetClient.setAssetAtomUrl(eqTo(asset.id), any[String], any()))
      .thenReturn(Future.successful(Right(())))

    status(f.callAtom) shouldBe OK

    val created = ArgumentCaptor.forClass(classOf[Atom])
    verify(f.preview).createAtom(created.capture())
    created.getValue.tdata.title shouldBe asset.title
    created.getValue.tdata.description shouldBe None
  }

  it should "return an error and retry the Iconik update for an existing atom" in {
    val f = new Fixture()
    val atomUrl = "https://example.test/videos/atom-1"
    when(f.mappings.getOrClaim(eqTo(asset.id), any[String]))
      .thenReturn(Right(mapping))
    when(f.assetClient.setAssetAtomUrl(asset.id, atomUrl, f.credentials))
      .thenReturn(
        Future.successful(Left(IconikRequestFailure("Iconik unavailable"))),
        Future.successful(Right(()))
      )

    status(f.callAtom) shouldBe BAD_GATEWAY
    status(f.callAtom) shouldBe OK
    verify(f.assetClient, times(2))
      .setAssetAtomUrl(asset.id, atomUrl, f.credentials)
    verify(f.preview, never).createAtom(any())
  }
}
