package util

import com.gu.media.logging.Logging
import com.typesafe.config.Config
import play.api.libs.json.Json
import play.api.mvc.{Result, Results}

import scala.concurrent.Future

class IconikSocialsIntegrationFeatureSwitch(config: Config) extends Logging {
  private val enabled =
    config.hasPath("iconik.socials.intergration.enabled") &&
      config.getBoolean("iconik.socials.intergration.enabled")

  def apply(action: => Future[Result]): Future[Result] =
    if (enabled) action
    else {
      log.warn("Iconik webhook processing is disabled")
      Future.successful(
        Results.ServiceUnavailable(
          Json.obj("error" -> "Iconik webhook processing is disabled")
        )
      )
    }
}
