package uk.gov.justice.digital.hmpps.locationsinsideprison.integration.wiremock

import com.fasterxml.jackson.databind.ObjectMapper
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalToJson
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching
import com.github.tomakehurst.wiremock.http.HttpHeader
import com.github.tomakehurst.wiremock.http.HttpHeaders
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.AttributeQuery
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.AttributeSearch
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.Matcher
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.Prisoner
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.PrisonerCellLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.SearchResult
import java.time.Duration
import java.time.LocalDate

class PrisonerSearchMockServer : WireMockServer(WIREMOCK_PORT) {
  companion object {
    private const val WIREMOCK_PORT = 8094
  }

  private val mapper = ObjectMapper().findAndRegisterModules()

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

  fun stubSearchByLocations(
    prisonId: String,
    locations: List<String>,
    returnResult: Boolean = false,
    numberOfPrisonersInCell: Int = 1,
    prisoners: List<Prisoner>? = null,
  ) {
    val requestBody = mapper.writeValueAsString(
      /* value = */
      AttributeSearch(
        queries = listOf(
          AttributeQuery(
            matchers = listOf(
              Matcher(attribute = "prisonId", condition = "IS", searchTerm = prisonId),
              Matcher(
                attribute = "cellLocation",
                condition = "IN",
                searchTerm = locations.distinct().sorted().joinToString(","),
              ),
            ),
          ),
        ),
      ),
    )

    var result = SearchResult(
      content = mutableListOf(),
    )
    if (prisoners != null) {
      result = result.copy(content = prisoners)
    } else if (returnResult) {
      result = result.copy(
        content = locations.flatMapIndexed { index, location ->
          (0 until numberOfPrisonersInCell).map { prisonerIndex ->
            createPrisoner(
              prisonId = prisonId,
              cellLocation = location,
              prisonerCount = index * numberOfPrisonersInCell + prisonerIndex,
            )
          }
        },
      )
    }

    stubFor(
      post(urlPathMatching("/attribute-search"))
        .withRequestBody(
          equalToJson(requestBody, true, false),
        )
        .willReturn(
          aResponse()
            .withHeader("Content-Type", "application/json")
            .withBody(mapper.writeValueAsBytes(result))
            .withStatus(200),
        ),
    )
  }

  fun stubCountPrisonersCurrentlyIn(prisonId: String, total: Int?, delay: Duration = Duration.ZERO) {
    val requestBody = mapper.writeValueAsString(
      AttributeSearch(
        queries = listOf(
          AttributeQuery(
            matchers = listOf(
              Matcher(attribute = "prisonId", condition = "IS", searchTerm = prisonId),
              Matcher(attribute = "inOutStatus", condition = "IS", searchTerm = "IN"),
            ),
          ),
        ),
      ),
    )
    stubFor(
      post("/attribute-search?size=1&responseFields=prisonerNumber")
        .withRequestBody(equalToJson(requestBody, true, false))
        .willReturn(
          aResponse()
            .withHeader("Content-Type", "application/json")
            // as Prisoner Search returns it: one prisoner with only the field asked for, and the total
            .withBody("""{"content": [{"prisonerNumber": "A1000AA"}], "totalElements": $total, "size": 1, "number": 0}""")
            .withFixedDelay(delay.toMillis().toInt())
            .withStatus(200),
        ),
    )
  }

  fun stubGetPrisoner(prisoner: PrisonerCellLocation) {
    stubFor(
      get(urlPathMatching("/prisoner/${prisoner.prisonerNumber}"))
        .willReturn(
          aResponse()
            .withHeader("Content-Type", "application/json")
            .withBody(mapper.writeValueAsBytes(prisoner))
            .withStatus(200),
        ),
    )
  }

  fun stubGetPrisonerEmpty(prisonerNumber: String) {
    stubFor(
      get(urlPathMatching("/prisoner/$prisonerNumber"))
        .willReturn(aResponse().withStatus(200)),
    )
  }

  fun stubGetPrisonerError(prisonerNumber: String, status: Int) {
    stubFor(
      get(urlPathMatching("/prisoner/$prisonerNumber"))
        .willReturn(
          aResponse()
            .withHeader("Content-Type", "application/json")
            .withBody("""{"status": $status, "userMessage": "Error for $prisonerNumber"}""")
            .withStatus(status),
        ),
    )
  }

  fun stubNoPrisonersInPrison(prisonId: String) {
    stubFor(
      get(urlPathMatching("/prisoner-search/prison/$prisonId"))
        .willReturn(
          aResponse()
            .withHeader("Content-Type", "application/json")
            .withBody(mapper.writeValueAsBytes(SearchResult(content = emptyList())))
            .withStatus(200),
        ),
    )
  }

  fun stubAllPrisonersInPrison(
    prisonId: String,
  ) {
    val result = SearchResult(
      content = listOf(
        createPrisoner(prisonId = prisonId, cellLocation = "Z-1-001", prisonerCount = 1000, inOutStatus = "IN", status = "ACTIVE IN"),
        createPrisoner(prisonId = prisonId, cellLocation = "Z-1-002", prisonerCount = 1001, inOutStatus = "OUT", status = "ACTIVE OUT"),
        createPrisoner(prisonId = prisonId, cellLocation = "Z-1-003", prisonerCount = 1002, inOutStatus = "IN", status = "ACTIVE IN"),
        createPrisoner(prisonId = prisonId, cellLocation = "RECP", prisonerCount = 1003, inOutStatus = "IN", status = "ACTIVE IN"),
        createPrisoner(prisonId = prisonId, cellLocation = "TAP", prisonerCount = 1004, inOutStatus = "IN", status = "ACTIVE IN"),
        createPrisoner(prisonId = prisonId, cellLocation = "COURT", prisonerCount = 1005, inOutStatus = "IN", status = "ACTIVE IN"),
        createPrisoner(prisonId = prisonId, cellLocation = "COURT", prisonerCount = 1006, inOutStatus = "OUT", status = "ACTIVE OUT", lastMovementTypeCode = "CRT", lastMovementDate = LocalDate.of(2023, 12, 4)),
        createPrisoner(prisonId = prisonId, cellLocation = "RECP", prisonerCount = 1007, inOutStatus = "IN", status = "ACTIVE IN"),
        createPrisoner(prisonId = prisonId, cellLocation = "RECP", prisonerCount = 1008, inOutStatus = "OUT", status = "ACTIVE OUT"),
        createPrisoner(prisonId = prisonId, cellLocation = "CSWAP", prisonerCount = 1009, inOutStatus = "IN", status = "ACTIVE IN"),
        createPrisoner(prisonId = prisonId, cellLocation = "CSWAP", prisonerCount = 1010, inOutStatus = "OUT", status = "ACTIVE OUT"),
        createPrisoner(prisonId = prisonId, cellLocation = "TAP", prisonerCount = 1011, inOutStatus = "OUT", status = "ACTIVE OUT", lastMovementTypeCode = "TAP"),
      ),
    )

    stubFor(
      get(urlPathMatching("/prisoner-search/prison/$prisonId"))
        .willReturn(
          aResponse()
            .withHeader("Content-Type", "application/json")
            .withBody(mapper.writeValueAsBytes(result))
            .withStatus(200),
        ),
    )
  }
}

fun createPrisoner(prisonId: String, cellLocation: String, prisonerCount: Int, status: String = "ACTIVE IN", inOutStatus: String = "IN", lastMovementTypeCode: String = "ADM", lastMovementDate: LocalDate? = null) = Prisoner(
  prisonerNumber = "A${prisonerCount.toString().padStart(4, '0')}AA",
  firstName = "Firstname-$prisonerCount",
  lastName = "Surname-$prisonerCount",
  prisonId = prisonId,
  prisonName = prisonId,
  cellLocation = cellLocation,
  gender = "MALE",
  status = status,
  lastMovementTypeCode = lastMovementTypeCode,
  lastMovementDate = lastMovementDate,
  inOutStatus = inOutStatus,
  csra = "High",
  category = "C",
  alerts = emptyList(),
)
