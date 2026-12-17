package model.commands

import com.gu.atom.data.{
  IDNotFound,
  PreviewDynamoDataStoreV2,
  PublishedDynamoDataStoreV2
}
import com.gu.media.model.{
  MediaAtom,
  MediaAtomPublishSettings,
  Platform,
  PrivacyStatus
}
import com.gu.media.{
  Capi,
  MediaAtomMakerPermissionsProvider,
  Permissions,
  TestHelpers
}
import com.gu.pandomainauth.model.User
import data.{DataStores, MediaAtomPublishSettingsStore}
import org.mockito.MockitoSugar.{mock, when}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import util.{AWSConfig, ThumbnailGenerator, YouTube}

class PublishAtomCommandTest extends AnyFlatSpec with Matchers {

  private val atomId = "atom-123"
  private val channelId = "restricted-channel"

  private def buildCommand(
      canMakePublic: Boolean,
      privacyStatus: PrivacyStatus
  ): PublishAtomCommand = {
    val stores = mock[DataStores]
    val previewStore = mock[PreviewDynamoDataStoreV2]
    val publishedStore = mock[PublishedDynamoDataStoreV2]
    val publishSettingsStore = mock[MediaAtomPublishSettingsStore]
    val youtube = mock[YouTube]
    val capi = mock[Capi]
    val permissionsProvider = mock[MediaAtomMakerPermissionsProvider]
    val awsConfig = mock[AWSConfig]
    val thumbnailGenerator = mock[ThumbnailGenerator]
    val user = User("First", "Last", "user@example.com", None)

    val appAtom: MediaAtom = TestHelpers.emptyAppMediaAtom.copy(
      id = atomId,
      title = "Test atom",
      activeVersion = Some(1L),
      channelId = Some(channelId),
      privacyStatus = Some(privacyStatus),
      assets = List(
        TestHelpers.emptyAsset.copy(
          platform = Platform.Youtube,
          id = "yt-123",
          version = 1L
        )
      )
    )

    when(stores.preview).thenReturn(previewStore)
    when(stores.published).thenReturn(publishedStore)
    when(stores.mediaAtomPublishSettingsStore).thenReturn(publishSettingsStore)
    when(previewStore.getAtom(atomId)).thenReturn(Right(appAtom.asThrift))
    when(publishedStore.getAtom(atomId)).thenReturn(Left(IDNotFound))
    when(publishSettingsStore.get(atomId))
      .thenReturn(MediaAtomPublishSettings(atomId))
    when(youtube.channelsRequiringPermission).thenReturn(Set(channelId))
    when(permissionsProvider.getStatusPermissions(user)).thenReturn(
      Permissions(setVideosOnAllChannelsPublic = canMakePublic)
    )

    PublishAtomCommand(
      id = atomId,
      stores = stores,
      youtube = youtube,
      user = user,
      capi = capi,
      permissionsProvider = permissionsProvider,
      awsConfig = awsConfig,
      thumbnailGenerator = thumbnailGenerator
    )
  }

  "PublishAtomCommand" should "reject first-publish public YouTube atoms when the user lacks permission" in {
    val command = buildCommand(
      canMakePublic = false,
      privacyStatus = PrivacyStatus.Public
    )

    val ex = intercept[CommandException] {
      command.process()
    }

    ex.responseCode shouldBe 403
    ex.msg shouldBe "Failed to publish atom: You do not have permission to publish this video as public"
  }
}
