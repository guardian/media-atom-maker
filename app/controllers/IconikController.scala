package controllers

import com.gu.atom.data.IDNotFound
import java.time.Instant
import com.gu.media.logging.Logging
import com.gu.media.iconik.{
  IconikAsset,
  IconikTimestamp,
  IconikAssetAtom,
  IconikAssetClient,
  IconikCredentials,
  IconikFile,
  IconikPublicationClient,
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
import model.commands.CreateAtomFromIconikAssetCommand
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
import util.{
  AWSConfig,
  IconikFileUploader,
  IconikSocialsIntegrationFeatureSwitch,
  IconikThumbnailUploader
}
import views.html.helper.CSRF

class IconikController(
    val config: Config,
    val awsConfig: AWSConfig,
    val authActions: HMACAuthActions,
    override val stores: DataStores,
    val syncService: IconikSyncService[DynamoReadError],
    iconikAssetClient: IconikAssetClient,
    iconikPublicationClient: IconikPublicationClient,
    iconikCredentials: IconikCredentials,
    uploader: IconikFileUploader,
    thumbnailUploader: IconikThumbnailUploader,
    val controllerComponents: ControllerComponents
) extends BaseController
    with UnpackedDataStores
    with JsonRequestParsing
    with Logging {

  import authActions.{APIAuthAction, APIHMACAuthAction, AuthAction}

  private implicit val executionContext: ExecutionContext =
    controllerComponents.executionContext

  private val socialsIntegrationFeatureSwitch =
    new IconikSocialsIntegrationFeatureSwitch(config)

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

  def getAssetOfAtom(atomId: String): Action[AnyContent] =
    APIAuthAction.async {
      socialsIntegrationFeatureSwitch {
        withAssetOfAtom(atomId) { mapping =>
          Future.successful(Ok(Json.obj("id" -> mapping.assetId)))
        }
      }
    }

  def getPublications(atomId: String): Action[AnyContent] =
    APIAuthAction.async {
      socialsIntegrationFeatureSwitch {
        withAssetOfAtom(atomId) { mapping =>
          iconikPublicationClient
            .getPublications(mapping.assetId, iconikCredentials)
            .map {
              case Right(publications) => Ok(Json.toJson(publications))
              case Left(failure) =>
                failure.cause.fold(log.error(failure.message))(
                  log.error(failure.message, _)
                )
                BadGateway(errorJson(failure.message))
            }
        }
      }
    }

  private def withAssetOfAtom(
      atomId: String
  )(f: IconikAssetAtom => Future[Result]): Future[Result] =
    stores.iconikAssetAtomStore.getByAtomId(atomId) match {
      case Left(error) =>
        log.error(
          s"dynamo failure finding the iconik asset of atom $atomId: ${DynamoReadError
              .describe(error)}"
        )
        Future.successful(
          ServiceUnavailable(errorJson("Failed to access DynamoDB"))
        )
      case Right(None) =>
        Future.successful(
          NotFound(errorJson(s"Atom $atomId has no Iconik asset"))
        )
      case Right(Some(mapping)) => f(mapping)
    }

  def createOrUpdateFile(assetId: String): Action[AnyContent] =
    APIHMACAuthAction.async { implicit req =>
      socialsIntegrationFeatureSwitch {
        withAsset(assetId) { asset =>
          withExistingAtom(assetId) { atom =>
            IconikFile.selectSourceFile(asset.files) match {
              case None =>
                log.warn(s"Iconik asset $assetId has no closed file to upload")
                Future.successful(
                  ServiceUnavailable(errorJson("No closed file to upload"))
                )
              case Some(file) =>
                val publishedAt = req.body.asJson
                  .flatMap(json => (json \ "date_created").asOpt[String])
                  .flatMap(IconikTimestamp.parse)
                  // Fall back to current time if date_created is missing
                  .getOrElse(Instant.now())
                uploadFile(atom, asset, file, publishedAt, req.user)
            }
          }
        }
      }
    }

  def createOrUpdateAtom(assetId: String): Action[AnyContent] =
    APIHMACAuthAction.async { implicit req =>
      socialsIntegrationFeatureSwitch {
        withAsset(assetId) { asset =>
          withExistingOrCreatedAtom(asset, req.user) { (mapping, _) =>
            val atomUrl =
              s"https://${config.getString("host")}/videos/${mapping.atomId}"
            iconikAssetClient
              .setAssetAtomUrl(assetId, atomUrl, iconikCredentials)
              .map {
                case Right(_) =>
                  Ok(
                    Json.obj(
                      "assetId" -> mapping.assetId,
                      "atomId" -> mapping.atomId
                    )
                  )
                case Left(failure) =>
                  val message =
                    s"Failed to update Atom URL for Iconik asset $assetId"
                  failure.cause.fold(
                    log.error(s"$message: ${failure.message}")
                  )(log.error(message, _))
                  BadGateway(
                    errorJson("Failed to update Atom URL in Iconik")
                  )
              }
          }
        }
      }
    }

  private def uploadFile(
      atom: MediaAtom,
      asset: IconikAsset,
      file: IconikFile,
      publishedAt: Instant,
      user: PandaUser
  ): Future[Result] = {
    val assetId = asset.id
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
        startUpload(atom, asset, file, publishedAt, user)
    }
  }

  private def startUpload(
      atom: MediaAtom,
      asset: IconikAsset,
      file: IconikFile,
      publishedAt: Instant,
      user: PandaUser
  ): Future[Result] = {
    val assetId = asset.id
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
      .start(atom, assetId, file, user.email)
      .flatMap {
        case Left(error) =>
          release()
          Future.successful(BadGateway(errorJson(error)))

        case Right(started) =>
          stores.iconikAssetAtomStore
            .recordUploadId(assetId, file.id, started.uploadId)
            .left
            .foreach(error =>
              log.warn(
                s"failed to record upload ${started.uploadId} for iconik asset $assetId: $error"
              )
            )
          val iconikVersion = asset.versionPublishedAt(publishedAt)
          iconikVersion.foreach { iconikVersion =>
            stores.iconikAssetAtomStore
              .recordVersion(assetId, started.version, iconikVersion.id)
              .left
              .foreach(error =>
                log.warn(
                  s"failed to record iconik version ${iconikVersion.id} as atom version ${started.version} for asset $assetId: $error"
                )
              )
          }
          // The video keeps copying in the background while the thumbnail is
          // copied. A thumbnail failure is reported but doesn't fail the upload.
          thumbnailUploader.start(atom, asset, user).map { thumbnail =>
            Accepted(
              Json.obj(
                "atomId" -> atom.id,
                "uploadId" -> started.uploadId,
                "version" -> started.version,
                "filename" -> started.filename,
                "size" -> started.size,
                "publishedAt" -> publishedAt.toString,
                "iconikVersionId" -> iconikVersion.map(_.id),
                "thumbnail" -> thumbnail.fold(
                  error => Json.obj("uploaded" -> false, "error" -> error),
                  _ => Json.obj("uploaded" -> true)
                )
              )
            )
          }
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

  private def withExistingAtom(assetId: String)(
      f: MediaAtom => Future[Result]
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
        log.warn(s"No atom mapping for Iconik asset $assetId")
        Future.successful(NotFound(errorJson("Asset has no atom")))
      case Right(Some(mapping)) =>
        previewDataStore.getAtom(mapping.atomId) match {
          case Right(atom) =>
            f(
              MediaAtom.fromThrift(
                atom,
                MediaAtomPublishSettings(mapping.atomId)
              )
            )
          case Left(IDNotFound) =>
            log.warn(
              s"Atom ${mapping.atomId} for Iconik asset $assetId not found"
            )
            Future.successful(NotFound(errorJson("Asset atom not found")))
          case Left(error) =>
            log.error(
              s"Failed to get atom ${mapping.atomId} for Iconik asset $assetId: ${error.msg}"
            )
            Future.successful(
              ServiceUnavailable(errorJson("Failed to fetch atom"))
            )
        }
    }

  // Finds or claims the atom ID for the asset and makes sure the atom exists
  private def withExistingOrCreatedAtom(asset: IconikAsset, user: PandaUser)(
      f: (IconikAssetAtom, MediaAtom) => Future[Result]
  ): Future[Result] =
    stores.iconikAssetAtomStore
      .getOrClaim(asset.id, randomUUID().toString) match {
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
                asset.id,
                mapping.atomId,
                asset.metadataValue("zype_title").getOrElse(asset.title),
                asset.metadataValue("zype_description"),
                stores,
                user
              ).process()
            )
          } catch {
            commandExceptionAsResult.andThen(Left(_))
          }
        created.fold(Future.successful, f(mapping, _))
    }

  private def errorJson(message: String) = Json.obj("error" -> message)

  def updateAtomMetadata(assetId: String): Action[AnyContent] =
    receiveAssetWebhook(assetId, "metadata update")

  private def receiveAssetWebhook(
      assetId: String,
      eventType: String
  ): Action[AnyContent] =
    APIHMACAuthAction { request =>
      request.body.asJson match {
        case Some(event) =>
          log.info(
            s"Received Iconik $eventType webhook for asset $assetId: ${Json.stringify(event)}"
          )
          Ok
        case None =>
          BadRequest("Unable to parse body as JSON")
      }
    }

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
