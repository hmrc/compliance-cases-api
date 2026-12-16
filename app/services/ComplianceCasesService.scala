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

import connectors.{ComplianceCasesConnector, HipRepaymentCasesConnector}
import javax.inject.Inject
import play.api.Configuration
import play.api.libs.json.JsValue
import uk.gov.hmrc.http.{HeaderCarrier, HttpResponse}

import scala.concurrent.{ExecutionContext, Future}

class ComplianceCasesService @Inject()(
  connector: ComplianceCasesConnector,
  hipConnector: HipRepaymentCasesConnector,
  config: Configuration
) {

  private val hipRepaymentCasesEnabled = config.get[Boolean]("feature.hip-repayment-cases.enabled")

  def createCase(request: JsValue, correlationId: String)
                (implicit hc: HeaderCarrier, ec: ExecutionContext): Future[Option[HttpResponse]] = {
    val isRepayment = (request \ "case" \ "caseType").as[String] == "Repayment"

    if (hipRepaymentCasesEnabled && isRepayment) {
      hipConnector.createCase(request, correlationId)
    } else {
      connector.createCase(request, correlationId)
    }
  }
}
