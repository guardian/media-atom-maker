package controllers

import com.gu.media.logging.Logging
import com.gu.media.model.MediaAtom
import com.gu.media.util.MediaAtomHelpers
import com.gu.pandahmac.HMACAuthActions
import data.{DataStores, UnpackedDataStores}
import model.commands.CommandExceptions.commandExceptionAsResult
import play.api.libs.json.Json
import play.api.mvc.{Action, AnyContent, BaseController, ControllerComponents}
import util.InstagramClient

import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

// Temporary controller for trying out publishing an atom's video to Instagram.
class InstagramTestController(
    val authActions: HMACAuthActions,
    override val stores: DataStores,
    instagram: Option[InstagramClient],
    val controllerComponents: ControllerComponents
) extends BaseController
    with UnpackedDataStores
    with Logging {

  import authActions.APIAuthAction

  private implicit val ec: ExecutionContext =
    controllerComponents.executionContext

  def publish(atomId: String): Action[AnyContent] = APIAuthAction.async {
    request =>
      instagram match {
        case None =>
          Future.successful(
            ServiceUnavailable(
              "Set INSTAGRAM_ACCESS_TOKEN and INSTAGRAM_USER_ID to use this endpoint"
            )
          )
        case Some(client) =>
          try {
            val atom = MediaAtom.fromThrift(
              getPreviewAtom(atomId),
              stores.mediaAtomPublishSettingsStore.get(atomId)
            )

            val caption =
              (request.body.asJson.getOrElse(Json.obj()) \ "caption")
                .asOpt[String]
                .getOrElse(atom.title)

            MediaAtomHelpers.findActiveSelfHostedAsset(
              atom,
              "video/mp4"
            ) match {
              case None =>
                Future.successful(
                  BadRequest("The atom has no active self-hosted mp4 asset")
                )
              case Some(asset) =>
                client
                  .publishVideo(asset.id, caption)
                  .map(result => Ok(result))
                  .recover { case NonFatal(e) =>
                    log.error(s"Instagram publish failed for atom $atomId", e)
                    BadGateway(Json.obj("error" -> e.getMessage))
                  }
            }
          } catch {
            commandExceptionAsResult.andThen(Future.successful(_))
          }
      }
  }
}
