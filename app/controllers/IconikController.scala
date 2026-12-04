package controllers

import com.gu.atom.data.IDNotFound
import com.gu.media.logging.Logging
import com.gu.media.iconik.{
  IconikAssetClient,
  IconikCredentials,
  IconikFile,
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
import scala.util.{Failure, Success, Try}
import java.util.UUID.randomUUID
import util.{AWSConfig, IconikFileUploader}
import views.html.helper.CSRF

class IconikController(
    val config: Config,
    val awsConfig: AWSConfig,
    val authActions: HMACAuthActions,
    override val stores: DataStores,
    val syncService: IconikSyncService[DynamoReadError],
    iconikAssetClient: IconikAssetClient,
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
      iconikAssetClient.getAsset(assetId, iconikCredentials).map {
        case Left(failure) =>
          val message = s"failed to get iconik asset $assetId"
          failure.cause.fold {
            log.error(s"$message: ${failure.message}")
          } { cause =>
            log.error(message, cause)
          }
          BadGateway(Json.obj("error" -> "Failed to fetch asset from Iconik"))

        case Right(None) =>
          log.warn(s"Iconik asset $assetId was not found")
          NotFound(Json.obj("error" -> s"Iconik asset $assetId not found"))

        case Right(Some(asset)) =>
          stores.iconikAssetAtomStore
            .getOrClaim(asset.id, randomUUID().toString) match {
            case Left(error) =>
              log.error(
                s"dynamo failure mapping iconik asset ${asset.id} to an atom: ${DynamoReadError
                    .describe(error)}"
              )
              ServiceUnavailable(
                Json.obj("error" -> "Failed to access DynamoDB")
              )

            case Right(mapping) =>
              try {
                CreateAtomFromIconikAssetCommand(
                  mapping.atomId,
                  asset.title,
                  stores,
                  req.user
                ).process()
                Ok(
                  Json.obj(
                    "assetId" -> mapping.assetId,
                    "atomId" -> mapping.atomId
                  )
                )
              } catch commandExceptionAsResult
          }
      }
    }

  // Copies the Iconik asset's production file into a new upload for an
  // existing atom. The copy continues in the background after the response.
  def uploadFile(assetId: String, atomId: String): Action[AnyContent] =
    APIHMACAuthAction.async { req =>
      Try(
        MediaAtom.fromThrift(
          getPreviewAtom(atomId),
          MediaAtomPublishSettings(atomId)
        )
      ) match {
        case Failure(error) =>
          Future.successful(
            commandExceptionAsResult.applyOrElse[Throwable, Result](
              error,
              e => throw e
            )
          )
        case Success(atom) =>
          iconikAssetClient.getAsset(assetId, iconikCredentials).flatMap {
            case Left(failure) =>
              Future.successful(BadGateway(errorJson(failure.message)))
            case Right(None) =>
              Future.successful(
                NotFound(errorJson(s"Iconik asset $assetId was not found"))
              )
            case Right(Some(asset)) =>
              IconikFile.selectSourceFile(asset.files) match {
                case None =>
                  Future.successful(
                    UnprocessableEntity(
                      errorJson(s"Iconik asset $assetId has no closed file")
                    )
                  )
                case Some(file) =>
                  uploader.start(atom, assetId, file, req.user.email).map {
                    case Left(error) => BadGateway(errorJson(error))
                    case Right(started) =>
                      Accepted(
                        Json.obj(
                          "id" -> started.uploadId,
                          "version" -> started.version,
                          "filename" -> started.filename,
                          "size" -> started.size
                        )
                      )
                  }
              }
          }
      }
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
