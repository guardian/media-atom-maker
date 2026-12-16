package controllers

import com.typesafe.config.ConfigFactory
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import play.api.mvc.Results
import play.api.test.Helpers._
import util.IconikWebhookSwitch

import scala.concurrent.Future

class IconikWebhookSwitchTest extends AnyFlatSpec with Matchers {
  "IconikWebhookSwitch" should "reject requests without running the action when disabled" in {
    val switch = new IconikWebhookSwitch(ConfigFactory.empty())
    var executed = false
    val result = switch {
      executed = true
      Future.successful(Results.Ok)
    }

    status(result) shouldBe SERVICE_UNAVAILABLE
    executed shouldBe false
  }

  it should "run the action when explicitly enabled" in {
    val switch = new IconikWebhookSwitch(
      ConfigFactory.parseString("iconik.webhook.enabled = true")
    )

    status(switch(Future.successful(Results.Accepted))) shouldBe ACCEPTED
  }
}
