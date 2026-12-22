package util

import com.gu.media.TestHelpers
import com.gu.media.iconik.{IconikAsset, IconikKeyframe}
import com.gu.media.model.{Image, ImageAsset, MediaAtom}
import com.gu.pandomainauth.model.User
import data.DataStores
import org.mockito.ArgumentMatchers.{any, eq => eqTo}
import org.mockito.MockitoSugar.{mock, never, verify, when}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.concurrent.ScalaFutures
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.PutObjectRequest

class IconikThumbnailUploaderTest
    extends AnyFlatSpec
    with Matchers
    with ScalaFutures {
  private val user = User("Test", "Editor", "test.editor@guardian.co.uk", None)
  private val atom: MediaAtom =
    TestHelpers.emptyAppMediaAtom.copy(id = "atom-1", title = "My video")
  private val keyframe = IconikKeyframe(
    "keyframe-1",
    "KEYFRAME",
    Some("CLOSED"),
    Some(960),
    Some(540),
    Some("https://iconik.example/keyframe-1.jpg")
  )
  private val asset =
    IconikAsset("asset-1", "Asset", keyframes = List(keyframe))
  private val image = Image(
    List(
      ImageAsset(Some("image/jpeg"), "https://uploads/x.jpg", None, None, None)
    ),
    None,
    "",
    None
  )

  private class Fixture(downloadFails: Boolean = false) {
    val s3Client: S3Client = mock[S3Client]
    val awsConfig: AWSConfig = mock[AWSConfig]
    when(awsConfig.s3Client).thenReturn(s3Client)
    when(awsConfig.getMandatoryString("aws.mediaconvert.destinationBucket"))
      .thenReturn("destination-bucket")
    when(awsConfig.getMandatoryString("aws.upload.selfHostedOrigin"))
      .thenReturn("https://uploads.example/")

    val imageUtil: S3ImageUtil = mock[S3ImageUtil]
    when(imageUtil.getS3Image(any[String], any[String], any[String]))
      .thenReturn(Some(image))

    var downloaded: List[String] = Nil
    var updated: List[MediaAtom] = Nil

    val uploader = new IconikThumbnailUploader(
      awsConfig,
      mock[DataStores],
      imageUtil
    ) {
      override protected def downloadFromIconik(url: String): Array[Byte] = {
        downloaded = downloaded :+ url
        if (downloadFails) throw new IllegalStateException("HTTP 403")
        Array[Byte](1, 2, 3)
      }
      override protected def loadAtom(atomId: String): MediaAtom =
        atom.copy(description = Some("edited meanwhile"))
      override protected def updateAtom(
          atom: MediaAtom,
          user: User
      ): Unit = updated = updated :+ atom
    }
  }

  "start" should "copy the keyframe to the bucket and set it as the atom's thumbnail" in {
    val f = new Fixture()

    f.uploader.start(atom, asset, user).futureValue

    f.downloaded shouldBe List("https://iconik.example/keyframe-1.jpg")

    val request = org.mockito.ArgumentCaptor.forClass(classOf[PutObjectRequest])
    verify(f.s3Client).putObject(request.capture(), any[RequestBody])
    request.getValue.bucket shouldBe "destination-bucket"
    request.getValue.key should fullyMatch regex
      """\d{4}/\d{2}/\d{2}/.*keyframe-1-iconik-keyframe\.jpg"""

    verify(f.imageUtil).getS3Image(
      eqTo("destination-bucket"),
      eqTo(request.getValue.key),
      eqTo("https://uploads.example")
    )
    f.updated.map(_.posterImage) shouldBe List(Some(image))
    // built on the freshly loaded atom, not the one from the request
    f.updated.map(_.description) shouldBe List(Some("edited meanwhile"))
  }

  it should "do nothing when the asset has no usable keyframe" in {
    val f = new Fixture()

    f.uploader.start(atom, asset.copy(keyframes = Nil), user).futureValue

    f.downloaded shouldBe Nil
    f.updated shouldBe Nil
    verify(f.s3Client, never).putObject(any[PutObjectRequest], any[RequestBody])
  }

  it should "leave the atom alone and fail the future when the download fails" in {
    val f = new Fixture(downloadFails = true)

    f.uploader.start(atom, asset, user).failed.futureValue shouldBe a[
      IllegalStateException
    ]

    f.updated shouldBe Nil
    verify(f.s3Client, never).putObject(any[PutObjectRequest], any[RequestBody])
  }
}
