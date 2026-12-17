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

package api

import com.github.tomakehurst.wiremock.client.WireMock.*
import helpers.{Fixtures, WireMockSpec}
import org.scalatestplus.play.PlaySpec
import play.api.libs.json.{JsObject, JsValue, Json}
import play.api.libs.ws.DefaultBodyReadables.readableAsString
import play.api.libs.ws.writeableOf_JsValue
import play.api.test.Helpers.*

class CreateRepaymentCaseHipISpec extends PlaySpec with WireMockSpec with Fixtures {

  private val hipEndpoint = "/compliance/civil-investigation-and-avoidance/api/CFSSuite/v1/CreateRepaymentCase"

  override def additionalConfig: Map[String, Any] = Map(
    "feature.hip-repayment-cases.enabled" -> true,
    "microservice.services.hip.port" -> wireMockPort,
    "microservice.services.hip.clientId" -> "client",
    "microservice.services.hip.clientSecret" -> "secret",
    "microservice.services.hip.originatorId" -> "test-originator"
  )

  private def repaymentRequest: JsObject = {
    val original = createRepaymentCaseJson.as[JsObject]
    original + ("case" -> ((original \ "case").as[JsObject] - "oudn"))
  }

  private def stubHip(status: Int, body: JsValue, expectedRequest: JsValue = repaymentRequest): Unit = {
    stubFor(post(urlEqualTo(hipEndpoint))
      .withHeader("Authorization", equalTo("Basic Y2xpZW50OnNlY3JldA=="))
      .withHeader("CorrelationId", equalTo(correlationId))
      .withHeader("gov-uk-originator-id", equalTo("test-originator"))
      .withHeader("Environment", equalTo("local"))
      .withRequestBody(equalToJson(expectedRequest.toString))
      .willReturn(aResponse().withStatus(status).withHeader(CONTENT_TYPE, "application/json").withBody(body.toString)))
  }

  override def beforeEach(): Unit = {
    super.beforeEach()
    stubPostWithResponseBody("/auth/authorise", OK, Json.obj("applicationId" -> "ID-1").toString)
    stubPostWithoutRequestAndResponseBody("/write/audit", NO_CONTENT)
    stubPostWithoutRequestAndResponseBody("/write/audit/merged", NO_CONTENT)
  }

  "POST /case with HIP repayments enabled" should {
    "return the case ID on success" in {
      stubHip(OK, Json.obj("status" -> "Success", "caseID" -> "CFSRP-9724", "sourceSystemKey" -> "VI00004-1"))

      val response = await(buildClient("/case")
        .withHttpHeaders("CorrelationId" -> correlationId, AUTHORIZATION -> "Bearer caller-token")
        .post(repaymentRequest))

      response.status mustBe OK
      Json.parse(response.body) mustBe Json.obj("caseID" -> "CFSRP-9724")
      verify(1, postRequestedFor(urlEqualTo(hipEndpoint)))
      verify(0, postRequestedFor(urlEqualTo("/organisations/case")))
    }

    "return 422 for a business failure in nested HoD envelopes" in {
      stubHip(INTERNAL_SERVER_ERROR, Json.obj("origin" -> "HoD", "response" -> Json.obj(
        "origin" -> "HoD", "response" -> Json.obj("status" -> "Fail", "errorCode" -> "006", "sourceSystemKey" -> "VI00004-1")
      )))

      val response = await(buildClient("/case")
        .withHttpHeaders("CorrelationId" -> correlationId, AUTHORIZATION -> "Bearer caller-token")
        .post(repaymentRequest))

      response.status mustBe UNPROCESSABLE_ENTITY
      Json.parse(response.body) mustBe Json.obj("caseType" -> "Repayment", "errors" -> Json.arr(
        Json.obj("code" -> "006", "message" -> "campaignId must match Caseflow equivalent")
      ))
      verify(1, postRequestedFor(urlEqualTo(hipEndpoint)))
      verify(0, postRequestedFor(urlEqualTo("/organisations/case")))
    }

    "return 422 when HIP returns HTTP 200 with Fail status" in {
      stubHip(OK, Json.obj("status" -> "Fail", "errorCode" -> "006", "sourceSystemKey" -> "VI00004-1"))

      val response = await(buildClient("/case")
        .withHttpHeaders("CorrelationId" -> correlationId, AUTHORIZATION -> "Bearer caller-token")
        .post(repaymentRequest))

      response.status mustBe UNPROCESSABLE_ENTITY
      Json.parse(response.body) mustBe Json.obj("caseType" -> "Repayment", "errors" -> Json.arr(
        Json.obj("code" -> "006", "message" -> "campaignId must match Caseflow equivalent")
      ))
      verify(1, postRequestedFor(urlEqualTo(hipEndpoint)))
      verify(0, postRequestedFor(urlEqualTo("/organisations/case")))
    }

    "return 500 on a HIP error without falling back to IF" in {
      stubHip(SERVICE_UNAVAILABLE, Json.obj("origin" -> "HIP", "response" -> Json.obj(
        "failures" -> Json.arr(Json.obj("type" -> "unavailable", "reason" -> "Unavailable"))
      )))

      val response = await(buildClient("/case")
        .withHttpHeaders("CorrelationId" -> correlationId, AUTHORIZATION -> "Bearer caller-token")
        .post(repaymentRequest))

      response.status mustBe INTERNAL_SERVER_ERROR
      Json.parse(response.body) mustBe Json.obj("code" -> "INTERNAL_SERVER_ERROR", "message" -> "Internal server error")
      verify(1, postRequestedFor(urlEqualTo(hipEndpoint)))
      verify(0, postRequestedFor(urlEqualTo("/organisations/case")))
    }

    "send Risk cases to IF" in {
      stubPostWithoutResponseBody("/organisations/case", OK, correlationId)

      val response = await(buildClient("/case")
        .withHttpHeaders("CorrelationId" -> correlationId, AUTHORIZATION -> "Bearer some-token")
        .post(createCaseRiskJson))

      response.status mustBe OK
      verify(1, postRequestedFor(urlEqualTo("/organisations/case")))
      verify(0, postRequestedFor(urlEqualTo(hipEndpoint)))
    }

    "forward requests with OUDN ownership" in {
      val original = createRepaymentCaseJson.as[JsObject]
      val request = original + ("case" -> ((original \ "case").as[JsObject] - "caseOwnerId"))
      stubHip(OK, Json.obj("status" -> "Success", "caseID" -> "CFSRP-9724", "sourceSystemKey" -> "VI00004-1"), request)

      val response = await(buildClient("/case")
        .withHttpHeaders("CorrelationId" -> correlationId, AUTHORIZATION -> "Bearer caller-token")
        .post(request))

      response.status mustBe OK
      Json.parse(response.body) mustBe Json.obj("caseID" -> "CFSRP-9724")
      verify(1, postRequestedFor(urlEqualTo(hipEndpoint)))
      verify(0, postRequestedFor(urlEqualTo("/organisations/case")))
    }

    "reject invalid requests before calling downstream" in {
      val response = await(buildClient("/case")
        .withHttpHeaders("CorrelationId" -> correlationId, AUTHORIZATION -> "Bearer caller-token")
        .post(repaymentRequest.deepMerge(Json.obj("case" -> Json.obj("claimDate" -> "20200417")))))

      response.status mustBe BAD_REQUEST
      verify(0, postRequestedFor(urlEqualTo(hipEndpoint)))
      verify(0, postRequestedFor(urlEqualTo("/organisations/case")))
    }
  }
}
