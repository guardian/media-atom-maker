package controllers

import com.gu.media.logging.Logging
import com.gu.media.model.MediaAtom
import com.gu.media.util.MediaAtomHelpers
import com.gu.pandahmac.HMACAuthActions
import data.{DataStores, UnpackedDataStores}
import model.commands.CommandExceptions.commandExceptionAsResult
import play.api.libs.json.{JsObject, Json}
import play.api.mvc.{Action, AnyContent, BaseController, ControllerComponents}
import util.InstagramClient

import java.util.concurrent.ConcurrentHashMap
import scala.concurrent.ExecutionContext
import scala.util.{Failure, Success}

// Temporary controller for trying out publishing an atom's video to Instagram.
// Instagram takes minutes to process a video, which is longer than the proxies
// in front of the app wait for a response, so publishing runs in the background
// and its progress is read from the status endpoint. Statuses are only kept in
// memory.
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

  private val statuses = new ConcurrentHashMap[String, JsObject]()

  def publish(atomId: String): Action[AnyContent] = APIAuthAction { request =>
    instagram match {
      case None =>
        ServiceUnavailable(
          "Set INSTAGRAM_ACCESS_TOKEN and INSTAGRAM_USER_ID to use this endpoint"
        )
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
              client.publishVideo(asset.id, caption).onComplete {
                case Success(result) =>
                  statuses.put(
                    atomId,
                    Json.obj(
                      "status" -> "posted",
                      "permalink" -> (result \ "permalink").as[String]
                    )
                  )
                case Failure(e) =>
                  log.error(s"Instagram publish failed for atom $atomId", e)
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
      case None         => NotFound("No Instagram post has been started")
    }
  }
}
