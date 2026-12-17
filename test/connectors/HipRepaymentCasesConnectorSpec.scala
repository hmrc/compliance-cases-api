/*
 * Copyright 2026 HM Revenue & Customs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package connectors

import caseData.ComplianceCasesExamples.fullCaseJson
import caseData.HipRepaymentCaseExamples.{hipSuccess, repaymentRequest}
import com.github.tomakehurst.wiremock.client.WireMock.*
import com.github.tomakehurst.wiremock.http.Fault
import org.scalatest.concurrent.{IntegrationPatience, ScalaFutures}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.play.guice.GuiceOneAppPerSuite
import play.api.Application
import play.api.inject.guice.GuiceApplicationBuilder
import play.api.libs.json.{JsObject, JsValue, Json}
import play.api.test.Helpers.*
import uk.gov.hmrc.http.{Authorization, HeaderCarrier, HttpResponse}

import scala.concurrent.ExecutionContext.Implicits.global

class HipRepaymentCasesConnectorSpec extends AnyWordSpec with Matchers with GuiceOneAppPerSuite
  with WireMockHelper with ScalaFutures with IntegrationPatience {

  private val endpoint = "/compliance/civil-investigation-and-avoidance/api/CFSSuite/v1/CreateRepaymentCase"
  private val correlationId = "a1e8057e-fbbc-47a8-a8b4-78d9f015c253"
  private implicit val hc: HeaderCarrier = HeaderCarrier()

  override implicit lazy val app: Application = new GuiceApplicationBuilder()
    .configure(
      "microservice.services.hip.port" -> server.port,
      "microservice.services.hip.clientId" -> "client",
      "microservice.services.hip.clientSecret" -> "secret",
      "microservice.services.hip.originatorId" -> "test-originator",
      "auditing.enabled" -> false
    )
    .build()

  private def connector = app.injector.instanceOf[HipRepaymentCasesConnector]

  private def createCase(): Option[HttpResponse] = {
    val response = connector.createCase(repaymentRequest, correlationId).futureValue
    server.verify(1, postRequestedFor(urlEqualTo(endpoint)))
    response
  }

  private def stubResponse(status: Int, body: JsValue): Unit = {
    server.stubFor(post(urlEqualTo(endpoint)).willReturn(
      aResponse().withStatus(status).withHeader(CONTENT_TYPE, "application/json").withBody(body.toString)
    ))
  }

  private def caseflowFailure(code: Option[String]): JsObject =
    Json.obj("status" -> "Fail", "sourceSystemKey" -> "VI00004-1") ++
      code.map(value => Json.obj("errorCode" -> value)).getOrElse(Json.obj())

  "HIP repayment connector" should {
    "forward the request unchanged with HIP headers" in {
      server.stubFor(post(urlEqualTo(endpoint))
        .withHeader(CONTENT_TYPE, containing("application/json"))
        .withHeader("Authorization", equalTo("Basic Y2xpZW50OnNlY3JldA=="))
        .withHeader("gov-uk-originator-id", equalTo("test-originator"))
        .withHeader("Environment", equalTo("local"))
        .withHeader("CorrelationId", equalTo(correlationId))
        .withRequestBody(equalToJson(repaymentRequest.toString))
        .willReturn(okJson(hipSuccess.toString)))

      val caller = HeaderCarrier(authorization = Some(Authorization("Bearer caller-token")))
      val response = connector.createCase(repaymentRequest, correlationId)(using caller, global).futureValue.get

      response.status shouldBe OK
      response.json shouldBe Json.obj("caseID" -> "CFSRP-9724")
      server.verify(1, postRequestedFor(urlEqualTo(endpoint)))
      val sent = server.findAll(postRequestedFor(urlEqualTo(endpoint))).get(0)
      sent.getHeaders.getHeader("Authorization").values().size() shouldBe 1
    }

    "read a success response in a HoD envelope" in {
      stubResponse(OK, Json.obj("origin" -> "HoD", "response" -> hipSuccess))

      createCase().get.json shouldBe Json.obj("caseID" -> "CFSRP-9724")
    }

    Seq(OK, BAD_REQUEST, INTERNAL_SERVER_ERROR).foreach { status =>
      s"return 422 for a business failure with HTTP $status" in {
        stubResponse(status, Json.obj("origin" -> "HoD", "response" -> caseflowFailure(Some("006"))))

        val response = createCase().get

        response.status shouldBe UNPROCESSABLE_ENTITY
        response.json shouldBe Json.obj("caseType" -> "Repayment", "errors" -> Json.arr(
          Json.obj("code" -> "006", "message" -> "campaignId must match Caseflow equivalent")
        ))
      }
    }

    "return 422 for a business failure in nested HoD envelopes" in {
      stubResponse(INTERNAL_SERVER_ERROR, Json.obj("origin" -> "HoD", "response" -> Json.obj(
        "origin" -> "HoD", "response" -> caseflowFailure(Some("006"))
      )))

      val response = createCase().get

      response.status shouldBe UNPROCESSABLE_ENTITY
      response.json shouldBe Json.obj("caseType" -> "Repayment", "errors" -> Json.arr(
        Json.obj("code" -> "006", "message" -> "campaignId must match Caseflow equivalent")
      ))
    }

    "return 422 for an unwrapped HTTP 200 business failure" in {
      stubResponse(OK, caseflowFailure(Some("008")))

      val response = createCase().get
      response.status shouldBe UNPROCESSABLE_ENTITY
      (response.json \ "errors")(0).as[JsObject].value("code").as[String] shouldBe "008"
    }

    Seq(Some("UNKNOWN"), None).foreach { code =>
      s"map an unknown or missing business error code to 999: $code" in {
        stubResponse(OK, caseflowFailure(code))

        val response = createCase().get
        response.status shouldBe UNPROCESSABLE_ENTITY
        (response.json \ "errors")(0).as[JsObject].value("code").as[String] shouldBe "999"
      }
    }

    Seq(BAD_REQUEST, UNAUTHORIZED, FORBIDDEN, NOT_FOUND, INTERNAL_SERVER_ERROR, SERVICE_UNAVAILABLE).foreach { status =>
      s"return None for a HIP platform error with HTTP $status" in {
        stubResponse(status, Json.obj("origin" -> "HIP", "response" -> Json.obj(
          "failures" -> Json.arr(Json.obj("type" -> "platform", "reason" -> "Downstream failure"))
        )))

        createCase() shouldBe None
      }
    }

    "reject business failures with HIP origin" in {
      stubResponse(BAD_REQUEST, Json.obj("origin" -> "HIP", "response" -> caseflowFailure(Some("006"))))

      createCase() shouldBe None
    }

    "reject business failures with nested HIP origin" in {
      stubResponse(INTERNAL_SERVER_ERROR, Json.obj("origin" -> "HoD", "response" -> Json.obj(
        "origin" -> "HIP", "response" -> caseflowFailure(Some("006"))
      )))

      createCase() shouldBe None
    }

    Seq(BAD_REQUEST, INTERNAL_SERVER_ERROR).foreach { status =>
      s"return None for a technical error with HTTP $status" in {
        stubResponse(status, Json.obj("origin" -> "HoD", "response" -> Json.obj(
          "origin" -> "HoD", "response" -> Json.obj(
            "error" -> "SSLHandshakeException", "message" -> "PKIX path validation failed",
            "timestamp" -> "2022-11-04T17:38:07.456276"
          )
        )))

        createCase() shouldBe None
      }
    }

    "reject a HoD envelope without a response" in {
      stubResponse(OK, Json.obj("origin" -> "HoD"))

      createCase() shouldBe None
    }

    Seq(
      Json.obj(), hipSuccess - "caseID", hipSuccess - "status",
      hipSuccess + ("caseID" -> Json.toJson("CFSP-123")), hipSuccess + ("caseID" -> Json.toJson(9724))
    ).foreach { body =>
      s"reject an invalid success response: $body" in {
        stubResponse(OK, body)

        createCase() shouldBe None
      }
    }

    "return None for malformed JSON" in {
      server.stubFor(post(urlEqualTo(endpoint)).willReturn(ok("not JSON")))

      createCase() shouldBe None
    }

    "return None on connection failure" in {
      server.stubFor(post(urlEqualTo(endpoint)).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)))

      connector.createCase(repaymentRequest, correlationId).futureValue shouldBe None
      server.verify(postRequestedFor(urlEqualTo(endpoint)))
    }

    "forward requests with OUDN ownership" in {
      val original = Json.parse(fullCaseJson).as[JsObject]
      val request = original + ("case" -> ((original \ "case").as[JsObject] - "caseOwnerId"))
      server.stubFor(post(urlEqualTo(endpoint))
        .withRequestBody(equalToJson(request.toString))
        .willReturn(okJson(hipSuccess.toString)))

      connector.createCase(request, correlationId).futureValue.get.json shouldBe Json.obj("caseID" -> "CFSRP-9724")
      server.verify(1, postRequestedFor(urlEqualTo(endpoint)))
    }
  }
}
