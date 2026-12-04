package controllers

import com.gu.media.iconik.{
  IconikAmbiguousProject,
  IconikApiClient,
  IconikAssetNotFound,
  IconikAsset,
  IconikAssetResolver,
  IconikAssetRequestError,
  IconikCredentials,
  IconikFile,
  IconikInvalidProjectHierarchy,
  IconikProjectNotFound,
  IconikStoredHierarchy
}
import com.gu.media.logging.Logging
import com.gu.media.model.{
  Category,
  ContentChangeDetails,
  IconikData,
  MediaAtom,
  MediaAtomBeforeCreation,
  MediaAtomPublishSettings,
  Platform,
  VideoPlayerFormat
}
import com.gu.pandahmac.HMACAuthActions
import com.gu.pandomainauth.model.{User => PandaUser}
import data.{DataStores, UnpackedDataStores}
import model.commands.CommandExceptions.commandExceptionAsResult
import model.commands.CreateAtomCommand
import play.api.libs.json.Json
import play.api.mvc.{
  Action,
  AnyContent,
  BaseController,
  ControllerComponents,
  Result
}

import util.IconikFileUploader

import scala.concurrent.{ExecutionContext, Future}
import scala.util.{Failure, Success, Try}

class IconikAssetController(
    authActions: HMACAuthActions,
    override val stores: DataStores,
    iconikApiClient: IconikApiClient,
    iconikCredentials: IconikCredentials,
    uploader: IconikFileUploader,
    val controllerComponents: ControllerComponents
) extends BaseController
    with Logging
    with UnpackedDataStores {

  import authActions.APIHMACAuthAction

  private implicit val executionContext: ExecutionContext =
    controllerComponents.executionContext

  private val resolver =
    new IconikAssetResolver(
      iconikApiClient,
      iconikCredentials,
      projectId =>
        Future {
          stores.iconikDataStore.getProject(projectId) match {
            case Right(project) =>
              project.map(p =>
                IconikStoredHierarchy(p.commissionId, p.workingGroupId)
              )
            case Left(error) =>
              log.warn(
                s"Failed to read Iconik project $projectId from the store, falling back to Iconik: $error"
              )
              None
          }
        }
    )

  def createAtomFromAsset(assetId: String): Action[AnyContent] =
    APIHMACAuthAction.async { req =>
      resolver.resolve(assetId).flatMap {
        case Left(error) =>
          Future.successful(error match {
            case _: IconikAssetNotFound => NotFound(errorJson(error.message))
            case _: IconikProjectNotFound | _: IconikAmbiguousProject |
                _: IconikInvalidProjectHierarchy =>
              UnprocessableEntity(errorJson(error.message))
            case IconikAssetRequestError(failure) =>
              failure.cause.fold(log.error(failure.message))(
                log.error(failure.message, _)
              )
              BadGateway(errorJson(failure.message))
          })
        case Right(asset) =>
          Future.successful(createAtom(asset, req.user))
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
          iconikApiClient.getAsset(assetId, iconikCredentials).flatMap {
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
                      errorJson(
                        s"Iconik asset $assetId has no closed file under '${IconikFile.productionDirectoryPrefix}'"
                      )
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

  private def createAtom(
      asset: IconikAsset,
      user: PandaUser
  ): Result =
    Try(
      CreateAtomCommand(atomData(asset), stores, user).process()
    ) match {
      case Success(atom) =>
        log.info(
          s"Created atom ${atom.id} from Iconik asset ${asset.assetId} in project ${asset.projectId}"
        )
        Ok(
          Json.obj(
            "id" -> atom.id,
            "iconikData" -> Json.obj(
              "assetId" -> asset.assetId,
              "projectId" -> asset.projectId
            )
          )
        )
      case Failure(error) =>
        commandExceptionAsResult.applyOrElse[Throwable, Result](
          error,
          e => throw e
        )
    }

  private def errorJson(message: String) = Json.obj("error" -> message)

  // Furniture (category, tags etc.) is left for the user to set in the UI
  private def atomData(asset: IconikAsset) =
    MediaAtomBeforeCreation(
      title = asset.title,
      description = None,
      posterImage = None,
      category = Category.News,
      source = None,
      contentChangeDetails = ContentChangeDetails(
        lastModified = None,
        created = None,
        published = None,
        revision = 1L,
        scheduledLaunch = None,
        embargo = None,
        expiry = None
      ),
      channelId = None,
      privacyStatus = None,
      youtubeCategoryId = None,
      keywords = Nil,
      license = None,
      blockAds = false,
      expiryDate = None,
      youtubeOverrideImage = None,
      trailImage = None,
      trailText = None,
      tags = Nil,
      byline = Nil,
      commissioningDesks = Nil,
      atomTagIds = Nil,
      legallySensitive = None,
      sensitive = None,
      optimisedForWeb = None,
      composerCommentsEnabled = None,
      suppressRelatedContent = None,
      videoPlayerFormat = Some(VideoPlayerFormat.Default),
      platform = Some(Platform.Url),
      iconikData = Some(
        IconikData(
          workingGroupId = Some(asset.workingGroupId),
          commissionId = Some(asset.commissionId),
          projectId = Some(asset.projectId),
          masterPlaceholderId = None
        )
      )
    )
}
