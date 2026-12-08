package controllers

import com.gu.media.iconik.{
  IconikApiClient,
  IconikAssetNotFound,
  IconikAsset,
  IconikAssetResolver,
  IconikAssetRequestError,
  IconikAssetVersion,
  IconikCredentials,
  IconikFile,
  IconikPublication,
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
              IconikAssetVersion.latest(asset.versions) match {
                case None =>
                  Future.successful(
                    UnprocessableEntity(
                      errorJson(s"Iconik asset $assetId has no versions")
                    )
                  )
                case Some(version) =>
                  iconikApiClient
                    .getVersionFiles(assetId, version.id, iconikCredentials)
                    .flatMap {
                      case Left(failure) =>
                        Future.successful(
                          BadGateway(errorJson(failure.message))
                        )
                      case Right(files) =>
                        IconikFile.selectSourceFile(files) match {
                          case None =>
                            Future.successful(
                              UnprocessableEntity(
                                errorJson(
                                  s"Iconik asset $assetId version ${version.id} has no closed file"
                                )
                              )
                            )
                          case Some(file) =>
                            startUpload(atom, assetId, file, req.user.email)
                        }
                    }
              }
          }
      }
    }

  private def startUpload(
      atom: MediaAtom,
      assetId: String,
      file: IconikFile,
      userEmail: String
  ): Future[Result] =
    uploader.start(atom, assetId, file, userEmail).map {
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

  private def createAtom(
      asset: IconikAsset,
      user: PandaUser
  ): Result = {
    asset.projectError.foreach(error =>
      log.warn(
        s"Creating atom from Iconik asset ${asset.assetId} without full Iconik project data: ${error.message}"
      )
    )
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

  def getPublications(assetId: String): Action[AnyContent] =
    APIHMACAuthAction.async {
      // The publications don't say which version was published, so the asset's
      // versions are used to infer it. They're optional: without them the
      // publications are still returned.
      val assetRequest = iconikApiClient.getAsset(assetId, iconikCredentials)
      val publicationsRequest =
        iconikApiClient.getPublications(assetId, iconikCredentials)

      for {
        assetResult <- assetRequest
        publicationsResult <- publicationsRequest
      } yield publicationsResult match {
        case Right(publications) =>
          val versions = assetResult match {
            case Right(Some(asset)) => asset.versions
            case _ =>
              log.warn(
                s"Couldn't read the versions of Iconik asset $assetId, so the published versions can't be inferred"
              )
              Nil
          }
          Ok(
            Json.toJson(
              publications.map(
                IconikPublication.withPossibleVersion(_, versions)
              )
            )
          )
        case Left(failure) =>
          failure.cause.fold(log.error(failure.message))(
            log.error(failure.message, _)
          )
          BadGateway(errorJson(failure.message))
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
