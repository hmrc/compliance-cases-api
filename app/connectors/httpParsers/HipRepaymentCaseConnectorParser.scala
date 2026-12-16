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

package connectors.httpParsers

import models.ErrorResponse
import play.api.http.Status.{BAD_REQUEST, INTERNAL_SERVER_ERROR, OK, UNPROCESSABLE_ENTITY}
import play.api.libs.json.{JsNull, JsString, JsValue, Json}
import uk.gov.hmrc.http.{HttpReads, HttpResponse}

import scala.annotation.tailrec

trait HipRepaymentCaseConnectorParser extends ComplianceCaseConnectorParser {

  @tailrec
  private def caseflowPayload(body: JsValue): JsValue = (body \ "origin").toOption match {
    case Some(JsString("HoD")) => caseflowPayload((body \ "response").toOption.getOrElse(JsNull))
    case Some(_) => JsNull
    case None => body
  }

  override def httpReads(correlationId: String, caseType: String): HttpReads[IFResponse] = (_, _, response) => {
    val payload = caseflowPayload(response.json)
    val creationStatus = (payload \ "status").asOpt[String]

    response.status match {
      case OK if creationStatus.contains("Success") =>
        (payload \ "caseID").asOpt[String].filter(_.matches("CFSRP-[0-9]{1,15}")) match {
          case Some(caseId) => Some(HttpResponse(OK, Json.obj("caseID" -> caseId).toString))
          case None =>
            logger.warn(s"[$correlationId] HIP returned a missing or invalid repayment case ID")
            None
        }
      case OK | BAD_REQUEST | INTERNAL_SERVER_ERROR if creationStatus.contains("Fail") =>
        val code = (payload \ "errorCode").asOpt[String].getOrElse("999")
        val errors = ErrorResponse(caseType, List(error(code, caseType)))
        Some(HttpResponse(UNPROCESSABLE_ENTITY, Json.toJson(errors).toString))
      case _ =>
        logger.warn(s"[$correlationId] Unexpected HIP repayment response: status ${response.status}, creation status $creationStatus")
        None
    }
  }
}
