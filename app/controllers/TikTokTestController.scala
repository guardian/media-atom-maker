package controllers

import com.gu.media.logging.Logging
import com.gu.media.model.MediaAtom
import com.gu.media.util.MediaAtomHelpers
import com.gu.pandahmac.HMACAuthActions
import data.{DataStores, UnpackedDataStores}
import model.commands.CommandExceptions.commandExceptionAsResult
import play.api.libs.json.{JsObject, Json}
import play.api.mvc.{Action, AnyContent, BaseController, ControllerComponents}
import util.TikTokClient

import java.util.concurrent.ConcurrentHashMap
import scala.concurrent.ExecutionContext
import scala.util.{Failure, Success}

// Temporary controller for trying out posting an atom's video to TikTok. As
// with Instagram, the post runs in the background and its status is only kept
// in memory.
class TikTokTestController(
    val authActions: HMACAuthActions,
    override val stores: DataStores,
    tiktok: Option[TikTokClient],
    val controllerComponents: ControllerComponents
) extends BaseController
    with UnpackedDataStores
    with Logging {

  import authActions.APIAuthAction

  private implicit val ec: ExecutionContext =
    controllerComponents.executionContext

  private val statuses = new ConcurrentHashMap[String, JsObject]()

  def publish(atomId: String): Action[AnyContent] = APIAuthAction { request =>
    tiktok match {
      case None =>
        ServiceUnavailable("Set TIKTOK_ACCESS_TOKEN to use this endpoint")
      case Some(client) =>
        try {
          val atom = MediaAtom.fromThrift(
            getPreviewAtom(atomId),
            stores.mediaAtomPublishSettingsStore.get(atomId)
          )

          val caption = (request.body.asJson.getOrElse(Json.obj()) \ "caption")
            .asOpt[String]
            .getOrElse(atom.title)

          MediaAtomHelpers.findActiveSelfHostedAsset(atom, "video/mp4") match {
            case None =>
              BadRequest("The atom has no active self-hosted mp4 asset")
            case Some(asset) =>
              statuses.put(atomId, Json.obj("status" -> "processing"))
              client.postVideo(asset.id, caption).onComplete {
                case Success(_) =>
                  statuses.put(atomId, Json.obj("status" -> "posted"))
                case Failure(e) =>
                  log.error(s"TikTok post failed for atom $atomId", e)
                  statuses.put(
                    atomId,
                    Json.obj("status" -> "failed", "error" -> e.getMessage)
                  )
              }
              Accepted(Json.obj("status" -> "processing"))
          }
        } catch {
          commandExceptionAsResult
        }
    }
  }

  def status(atomId: String): Action[AnyContent] = APIAuthAction {
    Option(statuses.get(atomId)) match {
      case Some(status) => Ok(status)
      case None         => NotFound("No TikTok post has been started")
    }
  }
}
