package model.commands

import java.util.Date

import com.gu.atom.data.{IDConflictError, IDNotFound}
import com.gu.contentatom.thrift.atom.media.{
  Category => ThriftCategory,
  MediaAtom => ThriftMediaAtom,
  Metadata => ThriftMetadata,
  SelfHostData => ThriftSelfHostData
}
import com.gu.contentatom.thrift.{
  AtomData,
  AtomType,
  ContentAtomEvent,
  ContentChangeDetails,
  EventType,
  Atom => ThriftAtom
}
import com.gu.media.logging.Logging
import com.gu.media.model.{
  AuditMessage,
  ChangeRecord,
  MediaAtom,
  MediaAtomPublishSettings,
  Platform,
  VideoPlayerFormat
}
import com.gu.pandomainauth.model.{User => PandaUser}
import data.DataStores
import model.commands.CommandExceptions._

import scala.util.{Failure, Success}

/** Creates a minimal atom with a known ID for an Iconik asset. Safe to repeat:
  * if the atom already exists it is returned unchanged.
  */
case class CreateAtomFromIconikAssetCommand(
    assetId: String,
    atomId: String,
    title: String,
    description: Option[String],
    override val stores: DataStores,
    user: PandaUser
) extends Command
    with Logging {

  type T = MediaAtom

  def process(): MediaAtom =
    previewDataStore.getAtom(atomId) match {
      case Right(existing) =>
        log.info(s"Atom $atomId already exists, not creating it again")
        MediaAtom.fromThrift(existing, MediaAtomPublishSettings(atomId))
      case Left(IDNotFound) => create()
      case Left(err)        => AtomDataStoreError(err.msg)
    }

  private def create(): MediaAtom = {
    log.info(
      s"Request to create new atom $atomId [$title] from Iconik asset $assetId"
    )

    val createdChangeRecord = Some(ChangeRecord.now(user).asThrift)

    val atom = ThriftAtom(
      id = atomId,
      atomType = AtomType.Media,
      labels = Nil,
      defaultHtml = "<div></div>", // No content set so empty div
      data = AtomData.Media(
        ThriftMediaAtom(
          title = title,
          assets = Nil,
          activeVersion = None,
          category = ThriftCategory.News,
          plutoProjectId = None,
          source = None,
          posterImage = None,
          duration = None,
          description = description,
          metadata = Some(
            ThriftMetadata(
              categoryId = None,
              channelId = None,
              privacyStatus = None,
              expiryDate = None,
              selfHost = Some(
                ThriftSelfHostData(
                  videoPlayerFormat = Some(VideoPlayerFormat.Default.asThrift)
                )
              )
            )
          ),
          platform = Some(Platform.Url.asThrift)
        )
      ),
      contentChangeDetails = ContentChangeDetails(
        lastModified = createdChangeRecord,
        created = createdChangeRecord,
        published = None,
        revision = 1L
      )
    )

    AuditMessage(atomId, "Iconik Create", getUsername(user)).logMessage()

    previewDataStore
      .createAtom(atom)
      .fold(
        {
          case IDConflictError =>
            log.error(
              s"Cannot create new atom $atomId. The id is already in use"
            )
            AtomIdConflict

          case other =>
            log.error(s"Cannot create new atom $atomId. $other")
            UnknownFailure
        },
        _ => {
          log.info(s"Successfully created new atom $atomId [$title]")

          val event =
            ContentAtomEvent(atom, EventType.Update, new Date().getTime)

          previewPublisher.publishAtomEvent(event) match {
            case Success(_) =>
              log.info(s"New atom published to preview $atomId [$title]")
              MediaAtom.fromThrift(atom, MediaAtomPublishSettings(atomId))

            case Failure(err) =>
              log.error(
                s"Unable to published new atom to preview $atomId [$title]",
                err
              )
              AtomPublishFailed(err.toString)
          }
        }
      )
  }
}
