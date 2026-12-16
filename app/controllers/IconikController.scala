package controllers

import com.gu.atom.data.IDNotFound
import com.gu.media.logging.Logging
import com.gu.media.iconik.{
  IconikAsset,
  IconikAssetAtom,
  IconikAssetClient,
  IconikCredentials,
  IconikFile,
  IconikFileClient,
  IconikMetadataSync,
  IconikPublication,
  IconikPublicationClient,
  IconikRequestFailure,
  IconikSyncService,
  IconikUpsertRequest,
  SyncCascadeBlocked,
  SyncDynamoError,
  SyncIconikError,
  SyncInvalidHierarchy,
  SyncWriteConflict,
  SyncNotFound
}
import com.gu.media.model.{MediaAtom, MediaAtomPublishSettings}
import com.gu.pandahmac.HMACAuthActions
import com.gu.pandomainauth.model.{User => PandaUser}
import com.typesafe.config.Config
import data.{DataStores, UnpackedDataStores}
import model.commands.CommandExceptions.commandExceptionAsResult
import model.commands.{CreateAtomFromIconikAssetCommand, UpdateAtomCommand}
import org.scanamo.DynamoReadError
import play.api.libs.json.Json
import play.api.mvc.{
  Action,
  AnyContent,
  BaseController,
  ControllerComponents,
  Cookie,
  Result
}
import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal
import java.util.UUID.randomUUID
import util.{AWSConfig, IconikFileUploader, IconikWebhookSwitch}
import views.html.helper.CSRF

class IconikController(
    val config: Config,
    val awsConfig: AWSConfig,
    val authActions: HMACAuthActions,
    override val stores: DataStores,
    val syncService: IconikSyncService[DynamoReadError],
    iconikAssetClient: IconikAssetClient,
    iconikPublicationClient: IconikPublicationClient,
    iconikFileClient: IconikFileClient,
    iconikCredentials: IconikCredentials,
    uploader: IconikFileUploader,
    val controllerComponents: ControllerComponents
) extends BaseController
    with UnpackedDataStores
    with JsonRequestParsing
    with Logging {

  import authActions.{APIAuthAction, APIHMACAuthAction, AuthAction}

  private implicit val executionContext: ExecutionContext =
    controllerComponents.executionContext

  private val webhookSwitch = new IconikWebhookSwitch(config)

  def getWorkingGroup(groupId: String): Action[AnyContent] = APIAuthAction {
    stores.iconikDataStore.getWorkingGroup(groupId) match {
      case Right(Some(group)) => Ok(Json.toJson(group))
      case Right(None) =>
        log.warn(s"no working group with ID $groupId")
        NotFound
      case Left(error) =>
        log.error(
          s"failed to get iconik working group with ID $groupId: $error"
        )
        InternalServerError
    }
  }

  def getWorkingGroups: Action[AnyContent] = APIAuthAction {
    stores.iconikDataStore.listWorkingGroups() match {
      case Left(error) =>
        log.error(s"failed to list iconik working groups: $error")
        InternalServerError
      case Right(iconikWorkingGroups) =>
        Ok(Json.toJson(iconikWorkingGroups))
    }
  }

  def getCommissionsByWorkingGroupId(groupId: String): Action[AnyContent] =
    APIAuthAction {
      stores.iconikDataStore.getCommissionsByWorkingGroupId(groupId) match {
        case Left(error) =>
          log.error(
            s"failed to get iconik commissions for working group ID $groupId: $error"
          )
          InternalServerError
        case Right(iconikCommissions) =>
          Ok(Json.toJson(iconikCommissions))
      }
    }

  def getCommissions: Action[AnyContent] = APIAuthAction {
    stores.iconikDataStore.listCommissions() match {
      case Left(error) =>
        log.error(s"failed to list iconik commissions: $error")
        InternalServerError
      case Right(iconikCommissions) =>
        Ok(Json.toJson(iconikCommissions))
    }
  }

  def getCommission(commissionId: String): Action[AnyContent] = APIAuthAction {
    stores.iconikDataStore.getCommission(commissionId) match {
      case Right(Some(commission)) => Ok(Json.toJson(commission))
      case Right(None) =>
        log.warn(s"no commission with ID $commissionId")
        NotFound
      case Left(error) =>
        log.error(
          s"failed to get iconik commission with ID $commissionId: $error"
        )
        InternalServerError
    }
  }

  def getProjectsByCommissionId(id: String): Action[AnyContent] =
    APIAuthAction {
      stores.iconikDataStore.getProjectsByCommissionId(id) match {
        case Left(error) =>
          log.error(
            s"failed to get iconik projects for commission ID $id: $error"
          )
          InternalServerError
        case Right(iconikProjects) =>
          Ok(Json.toJson(iconikProjects))
      }
    }

  def getProject(projectId: String): Action[AnyContent] = APIAuthAction {
    stores.iconikDataStore.getProject(projectId) match {
      case Right(Some(project)) => Ok(Json.toJson(project))
      case Right(None) =>
        log.warn(s"no project with ID $projectId")
        NotFound
      case Left(error) =>
        log.error(s"failed to get iconik project with ID $projectId: $error")
        InternalServerError
    }
  }

  def deleteCommission(id: String): Action[AnyContent] = APIHMACAuthAction {
    stores.iconikDataStore.deleteProjectsByCommissionId(id) match {
      case Left(error) =>
        log.error(
          s"failed to delete iconik projects for commission ID $id: $error"
        )
        InternalServerError
      case Right(_) =>
        stores.iconikDataStore.deleteCommission(id)
        Ok
    }
  }

  def upsertIconikData(): Action[AnyContent] = APIHMACAuthAction {
    implicit req =>
      parse[IconikUpsertRequest](req) { data: IconikUpsertRequest =>
        val project = stores.iconikDataStore.upsertIconikData(data)
        Ok(Json.toJson(project))
      }
  }

  def receiveWebhook(): Action[AnyContent] = APIHMACAuthAction { request =>
    request.body.asJson match {
      case Some(event) =>
        log.info(s"Received Iconik webhook: ${Json.stringify(event)}")
        Ok
      case None =>
        BadRequest("Unable to parse body as JSON")
    }
  }

  def receiveAssetCreated(assetId: String): Action[AnyContent] =
    APIHMACAuthAction.async { implicit req =>
      webhookSwitch {
        withAsset(assetId) { asset =>
          withAtom(asset, req.user) { (mapping, _) =>
            linkAtomInIconik(asset, mapping.atomId).map {
              case Left(_) =>
                BadGateway(errorJson("Failed to link the atom in Iconik"))
              case Right(_) =>
                Ok(
                  Json.obj(
                    "assetId" -> mapping.assetId,
                    "atomId" -> mapping.atomId
                  )
                )
            }
          }
        }
      }
    }

  /** Copies the Iconik asset's original file into a new self-hosted upload on
    * the asset's atom, creating the atom if the create webhook hasn't arrived
    * yet. Each file is only uploaded once. The copy continues in the background
    * after the response.
    */
  def uploadAsset(assetId: String): Action[AnyContent] =
    APIHMACAuthAction.async { implicit req =>
      webhookSwitch {
        withAsset(assetId) { asset =>
          withSourceFile(asset, webhookFileId(req.body)) { file =>
            withAtom(asset, req.user) { (mapping, atom) =>
              // Linking is best effort for this legacy upload endpoint.
              linkAtomInIconik(asset, mapping.atomId)
              uploadFile(atom, assetId, file, req.user.email)
            }
          }
        }
      }
    }

  private def uploadFile(
      atom: MediaAtom,
      assetId: String,
      file: IconikFile,
      userEmail: String
  ): Future[Result] =
    stores.iconikAssetAtomStore.claimFileUpload(assetId, file.id) match {
      case Left(error) =>
        log.error(
          s"dynamo failure claiming iconik file ${file.id} of asset $assetId: $error"
        )
        Future.successful(
          ServiceUnavailable(errorJson("Failed to access DynamoDB"))
        )

      case Right(false) =>
        log.info(
          s"Iconik file ${file.id} of asset $assetId was already uploaded to atom ${atom.id}"
        )
        Future.successful(Ok(Json.obj("status" -> "file already uploaded")))

      case Right(true) =>
        startUpload(atom, assetId, file, userEmail)
    }

  private def startUpload(
      atom: MediaAtom,
      assetId: String,
      file: IconikFile,
      userEmail: String
  ): Future[Result] = {
    def release(): Unit =
      stores.iconikAssetAtomStore
        .releaseFileUpload(assetId, file.id)
        .left
        .foreach(error =>
          log.error(
            s"failed to release claim on iconik file ${file.id} of asset $assetId: $error"
          )
        )

    uploader
      .start(atom, assetId, file, userEmail)
      .map {
        case Left(error) =>
          release()
          BadGateway(errorJson(error))

        case Right(started) =>
          stores.iconikAssetAtomStore
            .recordUploadId(assetId, file.id, started.uploadId)
            .left
            .foreach(error =>
              log.warn(
                s"failed to record upload ${started.uploadId} for iconik asset $assetId: $error"
              )
            )
          Accepted(
            Json.obj(
              "atomId" -> atom.id,
              "uploadId" -> started.uploadId,
              "version" -> started.version,
              "filename" -> started.filename,
              "size" -> started.size
            )
          )
      }
      .recover { case NonFatal(error) =>
        log.error(s"failed to start upload for iconik asset $assetId", error)
        release()
        InternalServerError(errorJson("Failed to start upload"))
      }
  }

  private def withAsset(assetId: String)(
      f: IconikAsset => Future[Result]
  ): Future[Result] =
    iconikAssetClient.getAsset(assetId, iconikCredentials).flatMap {
      case Left(failure) =>
        val message = s"failed to get iconik asset $assetId"
        failure.cause.fold {
          log.error(s"$message: ${failure.message}")
        } { cause =>
          log.error(message, cause)
        }
        Future.successful(
          BadGateway(errorJson("Failed to fetch asset from Iconik"))
        )

      case Right(None) =>
        log.warn(s"Iconik asset $assetId was not found")
        Future.successful(
          NotFound(errorJson(s"Iconik asset $assetId not found"))
        )

      case Right(Some(asset)) => f(asset)
    }

  // The file webhook's payload is the file, so `data.id` is the file ID
  private def webhookFileId(body: AnyContent): Option[String] =
    body.asJson.flatMap(json => (json \ "data" \ "id").asOpt[String])

  /** Finds the closed file to upload. The file from the webhook is looked up in
    * the Files API, because the asset's list of files can lag behind and still
    * show it as open. If it isn't closed yet, 503 makes SQS retry.
    */
  private def withSourceFile(asset: IconikAsset, fileId: Option[String])(
      f: IconikFile => Future[Result]
  ): Future[Result] =
    fileId match {
      case None =>
        IconikFile.selectSourceFile(asset.files) match {
          case Some(file) => f(file)
          case None       =>
            // Not an error: the file webhook may be for a proxy or an unfinished file
            log.info(s"Iconik asset ${asset.id} has no closed file to upload")
            Future.successful(
              Ok(Json.obj("status" -> "no closed file to upload"))
            )
        }

      case Some(id) =>
        iconikFileClient.getFile(asset.id, id, iconikCredentials).flatMap {
          case Left(failure) =>
            val message = s"failed to get iconik file $id of asset ${asset.id}"
            failure.cause.fold(log.error(s"$message: ${failure.message}"))(
              log.error(message, _)
            )
            Future.successful(
              BadGateway(errorJson("Failed to fetch file from Iconik"))
            )

          case Right(None) =>
            log.warn(s"Iconik file $id of asset ${asset.id} was not found")
            Future.successful(Ok(Json.obj("status" -> "file not found")))

          case Right(Some(file)) if file.status.contains("CLOSED") => f(file)

          case Right(Some(file)) =>
            log.info(
              s"Iconik file $id of asset ${asset.id} is ${file.status.getOrElse("unknown")}, retrying later"
            )
            Future.successful(
              ServiceUnavailable(errorJson("File is not closed yet"))
            )
        }
    }

  // Finds or claims the atom ID for the asset and makes sure the atom exists
  private def withAtom(asset: IconikAsset, user: PandaUser)(
      f: (IconikAssetAtom, MediaAtom) => Future[Result]
  ): Future[Result] =
    stores.iconikAssetAtomStore
      .getOrClaim(asset.id, randomUUID().toString, asset.title) match {
      case Left(error) =>
        log.error(
          s"dynamo failure mapping iconik asset ${asset.id} to an atom: ${DynamoReadError
              .describe(error)}"
        )
        Future.successful(
          ServiceUnavailable(errorJson("Failed to access DynamoDB"))
        )

      case Right(mapping) =>
        val created: Either[Result, MediaAtom] =
          try {
            Right(
              CreateAtomFromIconikAssetCommand(
                mapping.atomId,
                // Matches the title recorded when the mapping was claimed
                mapping.syncedTitle.getOrElse(asset.title),
                stores,
                user
              ).process()
            )
          } catch {
            commandExceptionAsResult.andThen(Left(_))
          }
        created.fold(Future.successful, f(mapping, _))
    }

  /** Called when the asset's metadata changes in Iconik. Fills in the atom's
    * title and duration from the asset, without overwriting edits made in MAM.
    */
  def receiveMetadataUpdated(assetId: String): Action[AnyContent] =
    APIHMACAuthAction.async { implicit req =>
      webhookSwitch {
        withAsset(assetId) { asset =>
          withExistingAtom(assetId) { (mapping, atom) =>
            iconikAssetClient.getMetadataTitle(assetId, iconikCredentials).map {
              case Left(failure) =>
                val message = s"failed to get metadata of iconik asset $assetId"
                failure.cause.fold(log.error(s"$message: ${failure.message}"))(
                  log.error(message, _)
                )
                BadGateway(errorJson("Failed to fetch metadata from Iconik"))
              case Right(title) =>
                linkAtomInIconik(asset, mapping.atomId)
                syncMetadata(asset, mapping, atom, req.user, title)
            }
          }
        }
      }
    }

  private def syncMetadata(
      asset: IconikAsset,
      mapping: IconikAssetAtom,
      atom: MediaAtom,
      user: PandaUser,
      sourceTitle: Option[String]
  ): Result =
    IconikMetadataSync.changes(asset, atom, mapping, sourceTitle) match {
      case None =>
        Ok(Json.obj("status" -> "no changes"))

      case Some(updated) =>
        try {
          UpdateAtomCommand(
            atom.id,
            updated,
            stores,
            user,
            awsConfig
          ).process()
          if (updated.title != atom.title)
            stores.iconikAssetAtomStore
              .recordSyncedTitle(asset.id, updated.title)
              .left
              .foreach(error =>
                log.warn(
                  s"failed to record synced title for iconik asset ${asset.id}: $error"
                )
              )
          log.info(
            s"Updated atom ${atom.id} from iconik asset ${asset.id} metadata"
          )
          Ok(
            Json.obj(
              "atomId" -> atom.id,
              "title" -> updated.title,
              "duration" -> updated.duration
            )
          )
        } catch {
          commandExceptionAsResult
        }
    }

  private def withExistingAtom(assetId: String)(
      f: (IconikAssetAtom, MediaAtom) => Future[Result]
  ): Future[Result] =
    stores.iconikAssetAtomStore.getByAssetId(assetId) match {
      case Left(error) =>
        log.error(
          s"dynamo failure getting iconik asset $assetId mapping: ${DynamoReadError.describe(error)}"
        )
        Future.successful(
          ServiceUnavailable(errorJson("Failed to access DynamoDB"))
        )
      case Right(None) =>
        log.info(s"Ignoring metadata for unpublished iconik asset $assetId")
        Future.successful(Ok(Json.obj("status" -> "asset has no atom")))
      case Right(Some(mapping)) =>
        previewDataStore.getAtom(mapping.atomId) match {
          case Right(atom) =>
            f(
              mapping,
              MediaAtom.fromThrift(
                atom,
                MediaAtomPublishSettings(mapping.atomId)
              )
            )
          case Left(error) =>
            log.warn(
              s"Failed to get atom ${mapping.atomId} for iconik asset $assetId: ${error.msg}"
            )
            Future.successful(
              ServiceUnavailable(errorJson("Failed to fetch atom"))
            )
        }
    }

  /** Creates the atom and starts the file upload when an asset is published. */
  def receivePublished(assetId: String): Action[AnyContent] =
    APIHMACAuthAction.async { req =>
      webhookSwitch {
        req.body.asJson.foreach(event =>
          log.info(s"Received Iconik publish webhook: ${Json.stringify(event)}")
        )
        withAsset(assetId) { asset =>
          withAtom(asset, req.user) { (mapping, atom) =>
            linkAtomInIconik(asset, mapping.atomId).flatMap {
              case Left(_) =>
                Future.successful(
                  BadGateway(errorJson("Failed to link the atom in Iconik"))
                )
              case Right(_) =>
                val metadataResult =
                  syncMetadata(
                    asset,
                    mapping,
                    atom,
                    req.user,
                    Some(asset.title)
                  )
                if (metadataResult.header.status == OK)
                  recordPublicationsAndUpload(asset, atom, req.user.email)
                else Future.successful(metadataResult)
            }
          }
        }
      }
    }

  private def recordPublicationsAndUpload(
      asset: IconikAsset,
      atom: MediaAtom,
      userEmail: String
  ): Future[Result] =
    iconikPublicationClient
      .getPublications(asset.id, iconikCredentials)
      .flatMap {
        case Left(failure) =>
          val message =
            s"failed to get publications of iconik asset ${asset.id}"
          failure.cause.fold(log.error(s"$message: ${failure.message}"))(
            log.error(message, _)
          )
          Future.successful(
            BadGateway(errorJson("Failed to fetch publications from Iconik"))
          )

        case Right(publications) =>
          stores.iconikAssetAtomStore
            .recordPublications(asset.id, publications) match {
            case Left(error) =>
              log.error(
                s"dynamo failure recording publications of iconik asset ${asset.id}: $error"
              )
              Future.successful(
                ServiceUnavailable(errorJson("Failed to access DynamoDB"))
              )

            case Right(false) =>
              log.error(
                s"Missing atom mapping while recording publications of iconik asset ${asset.id}"
              )
              Future.successful(
                ServiceUnavailable(errorJson("Asset has no atom mapping"))
              )

            case Right(true) =>
              IconikFile.selectSourceFile(asset.files) match {
                case None =>
                  log.warn(
                    s"Iconik asset ${asset.id} has no closed file to upload"
                  )
                  Future.successful(
                    ServiceUnavailable(errorJson("No closed file to upload"))
                  )
                case Some(file) =>
                  uploadFile(atom, asset.id, file, userEmail).map { result =>
                    if (
                      result.header.status == OK || result.header.status == ACCEPTED
                    )
                      Ok(Json.obj("publications" -> publications.size))
                    else result
                  }
              }
          }
      }

  /** Off-platform publications stored for the atom's Iconik asset. */
  def getAtomPublications(atomId: String): Action[AnyContent] =
    APIAuthAction {
      stores.iconikAssetAtomStore.getByAtomId(atomId) match {
        case Left(error) =>
          log.error(
            s"dynamo failure getting iconik publications of atom $atomId: ${DynamoReadError
                .describe(error)}"
          )
          ServiceUnavailable(errorJson("Failed to access DynamoDB"))

        case Right(mapping) =>
          val publications: List[IconikPublication] =
            mapping.flatMap(_.publications).getOrElse(Nil)
          Ok(
            Json.obj(
              "publications" -> publications,
              "updatedAt" -> mapping.flatMap(_.publicationsUpdatedAt)
            )
          )
      }
    }

  def getAtomIconikAsset(atomId: String): Action[AnyContent] =
    APIAuthAction {
      stores.iconikAssetAtomStore.getByAtomId(atomId) match {
        case Left(error) =>
          log.error(
            s"dynamo failure getting iconik asset of atom $atomId: ${DynamoReadError
                .describe(error)}"
          )
          ServiceUnavailable(errorJson("Failed to access DynamoDB"))

        case Right(None) =>
          NotFound(errorJson(s"Atom $atomId has no Iconik asset"))

        case Right(Some(mapping)) =>
          Ok(
            Json.obj(
              "assetId" -> mapping.assetId,
              "url" -> s"https://app.iconik.io/asset/${mapping.assetId}"
            )
          )
      }
    }

  private lazy val mamHost = config.getString("host")

  // Points the Iconik asset at its atom. Skipped when it already does, which
  // also stops the update webhooks this triggers from writing again.
  private def linkAtomInIconik(
      asset: IconikAsset,
      atomId: String
  ): Future[Either[IconikRequestFailure, Unit]] =
    if (asset.externalId.contains(atomId)) Future.successful(Right(()))
    else
      iconikAssetClient
        .setExternalReference(
          asset.id,
          atomId,
          s"https://$mamHost/videos/$atomId",
          iconikCredentials
        )
        .map { result =>
          result.fold(
            failure => {
              val message =
                s"failed to link atom $atomId in iconik asset ${asset.id}"
              failure.cause.fold(log.error(s"$message: ${failure.message}"))(
                log.error(message, _)
              )
            },
            _ => log.info(s"Linked atom $atomId in iconik asset ${asset.id}")
          )
          result
        }

  private def errorJson(message: String) = Json.obj("error" -> message)

  def syncCollection(id: String, dryRun: Boolean): Action[AnyContent] =
    APIHMACAuthAction.async {
      if (awsConfig.stage == "DEV") {
        Future.successful(
          Forbidden(
            Json.obj(
              "error" -> "Iconik sync is disabled in DEV because its collection tables are shared with CODE"
            )
          )
        )
      } else
        syncService
          .sync(id, dryRun)
          .map(
            _.fold(
              {
                case error: SyncNotFound =>
                  NotFound(Json.obj("error" -> error.message))
                case blocked: SyncCascadeBlocked =>
                  Conflict(blocked.toJson)
                case conflict: SyncWriteConflict =>
                  Conflict(
                    Json.obj(
                      "error" -> conflict.message,
                      "id" -> conflict.id,
                      "entityType" -> conflict.entityType
                    )
                  )
                case invalid: SyncInvalidHierarchy =>
                  UnprocessableEntity(
                    Json.obj("error" -> invalid.message, "id" -> invalid.id)
                  )
                case SyncIconikError(failure) =>
                  val message = s"failed to sync iconik collection $id"
                  failure.cause.fold {
                    log.error(s"$message: ${failure.message}")
                  } { cause =>
                    log.error(message, cause)
                  }
                  BadGateway(
                    Json
                      .obj("error" -> "Failed to fetch collection from Iconik")
                  )
                case SyncDynamoError(failure) =>
                  val message = s"dynamo failure syncing iconik collection $id"
                  failure.cause.fold {
                    log.error(s"$message: ${failure.message}")
                  } { cause =>
                    log.error(message, cause)
                  }
                  ServiceUnavailable(
                    Json
                      .obj(
                        "error" -> "Failed to access DynamoDB during Iconik sync"
                      )
                  )
              },
              result => Ok(result.toJson)
            )
          )
    }

  def openInIconik(atomId: String): Action[AnyContent] = AuthAction {
    implicit request =>
      previewDataStore.getAtom(atomId) match {
        case Left(IDNotFound) =>
          NotFound(
            "This atom ID does not appear to exist. Have you got the ID right?"
          )
        case Left(err) =>
          log.error(
            s"Error when trying to lookup $atomId in preview data store",
            err
          )
          InternalServerError("Error when trying to lookup atom status")
        case Right(atom) =>
          val iconikProjectId =
            MediaAtom
              .fromThrift(atom, MediaAtomPublishSettings(atomId))
              .iconikData
              .flatMap(_.projectId)
          iconikProjectId match {
            case Some(projectId) =>
              SeeOther(s"https://app.iconik.io/collection/$projectId")
            case None =>
              NotFound(
                views.html.VideoUIApp.notInIconik(atomId, CSRF.getToken.value)
              )
          }
      }
  }
}
