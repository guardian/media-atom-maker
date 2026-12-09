package controllers

import com.gu.media.iconik.{
  IconikApiClient,
  IconikAssetNotFound,
  IconikAsset,
  IconikAssetResolver,
  IconikAssetRequestError,
  IconikCredentials,
  IconikStoredHierarchy
}
import com.gu.media.logging.Logging
import com.gu.media.model.{
  Category,
  ContentChangeDetails,
  IconikData,
  MediaAtomBeforeCreation,
  Platform,
  VideoPlayerFormat
}
import com.gu.pandahmac.HMACAuthActions
import data.DataStores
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

import scala.concurrent.{ExecutionContext, Future}
import scala.util.{Failure, Success, Try}

class IconikAssetController(
    authActions: HMACAuthActions,
    stores: DataStores,
    iconikApiClient: IconikApiClient,
    iconikCredentials: IconikCredentials,
    val controllerComponents: ControllerComponents
) extends BaseController
    with Logging {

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
              throw new RuntimeException(
                s"Failed to read Iconik project $projectId from the store: $error"
              )
          }
        }
    )

  def createAtomFromAsset(assetId: String): Action[AnyContent] =
    APIHMACAuthAction.async { req =>
      resolver.resolve(assetId).flatMap {
        case Left(error) =>
          Future.successful(error match {
            case _: IconikAssetNotFound => NotFound(errorJson(error.message))
            case IconikAssetRequestError(failure) =>
              failure.cause.fold(log.error(failure.message))(
                log.error(failure.message, _)
              )
              BadGateway(errorJson(failure.message))
            case _ => UnprocessableEntity(errorJson(error.message))
          })
        case Right(asset) =>
          asset.projectError.foreach(issue =>
            log.warn(
              s"Creating atom from Iconik asset $assetId without full Iconik project data: ${issue.message}"
            )
          )
          Future.successful {
            Try(
              CreateAtomCommand(
                atomData(asset),
                stores,
                req.user
              ).process()
            ) match {
              case Success(atom) =>
                log.info(
                  s"Created atom ${atom.id} from Iconik asset $assetId in project ${asset.projectId}"
                )
                Ok(
                  Json.obj(
                    "id" -> atom.id,
                    "iconikData" -> Json.obj(
                      "assetId" -> asset.assetId,
                      "projectId" -> asset.projectId
                    ),
                    "warning" -> asset.projectError.map(_.message)
                  )
                )
              case Failure(error) =>
                commandExceptionAsResult.applyOrElse[Throwable, Result](
                  error,
                  e => throw e
                )
            }
          }
      }
    }

  private def errorJson(message: String) = Json.obj("error" -> message)

  // Furniture (category, tags etc.) is left for the user to set in the UI
  private def atomData(asset: IconikAsset) =
    MediaAtomBeforeCreation(
      title = asset.title,
      description = asset.description,
      posterImage = None,
      category = Category.News,
      source = asset.source,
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
          workingGroupId = asset.workingGroupId,
          commissionId = asset.commissionId,
          projectId = asset.projectId,
          masterPlaceholderId = None
        )
      )
    )
}
