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

import connectors.httpParsers.HipRepaymentCaseConnectorParser
import play.api.http.{ContentTypes, HeaderNames}
import play.api.libs.json.JsValue
import play.api.libs.ws.JsonBodyWritables.writeableOf_JsValue
import play.api.{Configuration, Logger}
import uk.gov.hmrc.http.client.HttpClientV2
import uk.gov.hmrc.http.{HeaderCarrier, HttpResponse, StringContextOps}
import uk.gov.hmrc.play.bootstrap.config.ServicesConfig

import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

@Singleton
class HipRepaymentCasesConnector @Inject()(
  httpClient: HttpClientV2,
  override val config: Configuration,
  servicesConfig: ServicesConfig
) extends HipRepaymentCaseConnectorParser {

  override val className: String = getClass.getSimpleName
  override val logger: Logger = Logger(className)

  private lazy val baseUrl = servicesConfig.baseUrl("hip")
  private lazy val endpoint = config.get[String]("microservice.services.hip.endpoints.create-repayment-case")
  private lazy val clientId = config.get[String]("microservice.services.hip.clientId")
  private lazy val clientSecret = config.get[String]("microservice.services.hip.clientSecret")
  private lazy val authorization = Base64.getEncoder.encodeToString(s"$clientId:$clientSecret".getBytes(StandardCharsets.UTF_8))

  private def headers(correlationId: String): Seq[(String, String)] = Seq(
    HeaderNames.CONTENT_TYPE -> ContentTypes.JSON,
    "CorrelationId" -> correlationId,
    "Authorization" -> s"Basic $authorization",
    "Environment" -> config.get[String]("microservice.services.hip.environment"),
    "gov-uk-originator-id" -> config.get[String]("microservice.services.hip.originatorId")
  )

  def createCase(request: JsValue, correlationId: String)
                (implicit hc: HeaderCarrier, ec: ExecutionContext): Future[Option[HttpResponse]] = {
    val url = s"$baseUrl$endpoint"
    httpClient.post(url"$url")(using hc.copy(authorization = None))
      .transform(_.addHttpHeaders(headers(correlationId)*))
      .withBody(request)
      .execute[IFResponse](using httpReads(correlationId, "Repayment"), ec)
      .recover {
        case NonFatal(e) =>
          logger.error(s"[$correlationId] HIP repayment case creation failed (${e.getClass.getSimpleName})")
          None
      }
  }
}
