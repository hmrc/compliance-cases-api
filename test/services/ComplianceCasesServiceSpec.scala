/*
 * Copyright 2024 HM Revenue & Customs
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

package services

import caseData.ComplianceCasesExamples.fullCaseJson
import caseData.HipRepaymentCaseExamples.repaymentRequest
import connectors.{ComplianceCasesConnector, HipRepaymentCasesConnector}
import org.mockito.ArgumentMatchers.{any, eq as eqTo}
import org.mockito.Mockito.{verifyNoInteractions, when}
import org.scalatest.concurrent.{IntegrationPatience, ScalaFutures}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike
import org.scalatestplus.mockito.MockitoSugar
import play.api.Configuration
import play.api.http.Status._
import play.api.libs.json.{JsObject, Json}
import uk.gov.hmrc.http.{HeaderCarrier, HttpResponse}

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future

class ComplianceCasesServiceSpec extends AnyWordSpecLike with Matchers with ScalaFutures with IntegrationPatience with MockitoSugar {

  implicit lazy val hc: HeaderCarrier = HeaderCarrier()

  private class Setup(hipEnabled: Boolean) {
    val ifConnector: ComplianceCasesConnector = mock[ComplianceCasesConnector]
    val hipConnector: HipRepaymentCasesConnector = mock[HipRepaymentCasesConnector]
    val service = new ComplianceCasesService(ifConnector, hipConnector, Configuration("feature.hip-repayment-cases.enabled" -> hipEnabled))
    val response = Some(HttpResponse(NO_CONTENT, ""))
  }

  "Service" should {
    "use IF when HIP is disabled" in {
      val setup = new Setup(false)
      when(setup.ifConnector.createCase(eqTo(repaymentRequest), eqTo("correlation-id"))(using any(), any()))
        .thenReturn(Future.successful(setup.response))

      setup.service.createCase(repaymentRequest, "correlation-id").futureValue shouldBe setup.response
      verifyNoInteractions(setup.hipConnector)
    }

    "use HIP for repayments when enabled" in {
      val setup = new Setup(true)
      when(setup.hipConnector.createCase(eqTo(repaymentRequest), eqTo("correlation-id"))(using any(), any()))
        .thenReturn(Future.successful(setup.response))

      setup.service.createCase(repaymentRequest, "correlation-id").futureValue shouldBe setup.response
      verifyNoInteractions(setup.ifConnector)
    }

    "use IF for Risk cases" in {
      val setup = new Setup(true)
      val request = repaymentRequest.deepMerge(Json.obj("case" -> Json.obj("caseType" -> "Risk")))
      when(setup.ifConnector.createCase(eqTo(request), eqTo("correlation-id"))(using any(), any()))
        .thenReturn(Future.successful(setup.response))

      setup.service.createCase(request, "correlation-id").futureValue shouldBe setup.response
      verifyNoInteractions(setup.hipConnector)
    }

    "not fall back to IF when HIP fails" in {
      val setup = new Setup(true)
      when(setup.hipConnector.createCase(eqTo(repaymentRequest), eqTo("correlation-id"))(using any(), any()))
        .thenReturn(Future.successful(None))

      setup.service.createCase(repaymentRequest, "correlation-id").futureValue shouldBe None
      verifyNoInteractions(setup.ifConnector)
    }

    "use HIP for repayments with OUDN ownership" in {
      val setup = new Setup(true)
      val original = Json.parse(fullCaseJson).as[JsObject]
      val request = original + ("case" -> ((original \ "case").as[JsObject] - "caseOwnerId"))
      when(setup.hipConnector.createCase(eqTo(request), eqTo("correlation-id"))(using any(), any()))
        .thenReturn(Future.successful(setup.response))

      setup.service.createCase(request, "correlation-id").futureValue shouldBe setup.response
      verifyNoInteractions(setup.ifConnector)
    }
  }
}
