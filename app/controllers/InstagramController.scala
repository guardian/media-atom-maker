package controllers

import com.gu.media.instagram.{
  InstagramApiClient,
  InstagramCredentials,
  InstagramPost,
  InstagramRequestFailure
}
import com.gu.media.logging.Logging
import com.gu.media.model.{MediaAtom, MediaAtomPublishSettings}
import com.gu.pandahmac.HMACAuthActions
import data.{DataStores, UnpackedDataStores}
import model.commands.CommandExceptions.commandExceptionAsResult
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

// Spike: publishes the atom's video to a single, configured Instagram account
class InstagramController(
    authActions: HMACAuthActions,
    override val stores: DataStores,
    instagramApiClient: InstagramApiClient,
    instagramCredentials: Option[InstagramCredentials],
    val controllerComponents: ControllerComponents
) extends BaseController
    with Logging
    with UnpackedDataStores {

  import authActions.APIHMACAuthAction

  private implicit val executionContext: ExecutionContext =
    controllerComponents.executionContext

  // Starts Instagram fetching and processing the atom's video. The caller polls
  // `getContainer` and then calls `publish` once Instagram has finished.
  def createContainer(atomId: String): Action[AnyContent] =
    APIHMACAuthAction.async {
      withCredentials { credentials =>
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
            InstagramPost.videoUrl(atom.assets, atom.activeVersion) match {
              case None =>
                Future.successful(
                  UnprocessableEntity(
                    errorJson(
                      s"Atom $atomId has no mp4 video asset in its active version"
                    )
                  )
                )
              case Some(videoUrl) =>
                instagramApiClient
                  .createReelContainer(
                    videoUrl,
                    InstagramPost.caption(atom.title, atom.description),
                    credentials
                  )
                  .map {
                    case Right(containerId) =>
                      Accepted(Json.obj("containerId" -> containerId))
                    case Left(failure) => badGateway(failure)
                  }
            }
        }
      }
    }

  def getContainer(containerId: String): Action[AnyContent] =
    APIHMACAuthAction.async {
      withCredentials { credentials =>
        instagramApiClient.getContainerStatus(containerId, credentials).map {
          case Right(status) =>
            Ok(
              Json.obj(
                "status" -> status.code,
                "detail" -> status.detail,
                "finished" -> status.isFinished,
                "failed" -> status.isFailed
              )
            )
          case Left(failure) => badGateway(failure)
        }
      }
    }

  def publish(containerId: String): Action[AnyContent] =
    APIHMACAuthAction.async { req =>
      withCredentials { credentials =>
        log.info(
          s"${req.user.email} is publishing Instagram container $containerId"
        )
        instagramApiClient.publish(containerId, credentials).map {
          case Right(media) =>
            Ok(
              Json.obj(
                "mediaId" -> media.id,
                "permalink" -> media.permalink
              )
            )
          case Left(failure) => badGateway(failure)
        }
      }
    }

  private def withCredentials(
      block: InstagramCredentials => Future[Result]
  ): Future[Result] =
    instagramCredentials match {
      case Some(credentials) => block(credentials)
      case None =>
        Future.successful(
          ServiceUnavailable(
            errorJson("Instagram publishing is not configured")
          )
        )
    }

  private def badGateway(failure: InstagramRequestFailure): Result = {
    failure.cause.fold(log.error(failure.message))(
      log.error(failure.message, _)
    )
    BadGateway(errorJson(failure.message))
  }

  private def errorJson(message: String) = Json.obj("error" -> message)
}
