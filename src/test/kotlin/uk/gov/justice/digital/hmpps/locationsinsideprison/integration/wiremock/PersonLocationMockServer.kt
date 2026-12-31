package uk.gov.justice.digital.hmpps.locationsinsideprison.integration.wiremock

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.http.HttpHeader
import com.github.tomakehurst.wiremock.http.HttpHeaders

class PersonLocationMockServer : WireMockServer(WIREMOCK_PORT) {
  companion object {
    private const val WIREMOCK_PORT = 8096
  }

  fun stubHealthPing(status: Int) {
    val stat = if (status == 200) "UP" else "DOWN"
    stubFor(
      get("/health/ping").willReturn(
        aResponse()
          .withHeaders(HttpHeaders(HttpHeader("Content-Type", "application/json")))
          .withBody("""{"status": "$stat"}""")
          .withStatus(status),
      ),
    )
  }

  fun stubMovementsToday(prisonId: String, arrived: Int = 0, departed: Int = 0, enRoute: Int = 0) = stubMovementsToday(prisonId, """{"arrived": $arrived, "departed": $departed, "enRoute": $enRoute}""")

  fun stubMovementsToday(prisonId: String, body: String) {
    stubFor(
      get("/integrations/prisons/$prisonId/arrival-departure-counts")
        .willReturn(
          aResponse()
            .withHeader("Content-Type", "application/json")
            .withBody(body)
            .withStatus(200),
        ),
    )
  }
}
