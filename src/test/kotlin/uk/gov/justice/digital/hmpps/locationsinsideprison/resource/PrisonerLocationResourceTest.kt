package uk.gov.justice.digital.hmpps.locationsinsideprison.resource

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.test.json.JsonCompareMode
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.CommonDataTestBase
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.EXPECTED_USERNAME
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LocationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.PrisonerCellLocation
import uk.gov.justice.hmpps.test.kotlin.auth.WithMockAuthUser
@WithMockAuthUser(username = EXPECTED_USERNAME)
class PrisonerLocationResourceTest : CommonDataTestBase() {

  @DisplayName("GET /prisoner-locations/id/{id}")
  @Nested
  inner class PrisonerLocationsTest {

    @Nested
    inner class Security {

      @Test
      fun `access forbidden when no authority`() {
        webTestClient.get().uri("/prisoner-locations/id/${cell1.id}")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.get().uri("/prisoner-locations/id/${cell1.id}")
          .headers(setAuthorisation(roles = listOf()))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.get().uri("/prisoner-locations/id/${cell1.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class HappyPath {

      @Test
      fun `can retrieve a map of prisoners in cells within this location`() {
        prisonerSearchMockServer.stubSearchByLocations(cell1.prisonId, listOf(cell1.getPathHierarchy(), cell1.getPathHierarchy()), true)
        webTestClient.get().uri("/prisoner-locations/id/${cell1.id}")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """
            [
              {
                "cellLocation": "Z-1-001",
                "prisoners": [
                  {
                    "prisonerNumber": "A0000AA",
                    "prisonId": "MDI",
                    "prisonName": "MDI",
                    "cellLocation": "Z-1-001",
                    "firstName": "Firstname-0",
                    "lastName": "Surname-0",
                    "gender": "MALE"
                  },
                  {
                    "prisonerNumber": "A0001AA",
                    "prisonId": "MDI",
                    "prisonName": "MDI",
                    "cellLocation": "Z-1-001",
                    "firstName": "Firstname-1",
                    "lastName": "Surname-1",
                    "gender": "MALE"
                }
            ]
          }
          ]
          """,
            JsonCompareMode.LENIENT,
          )
      }
    }
  }

  @Nested
  inner class PrisonerPrisonIdTest {
    @Nested
    inner class Security {

      @Test
      fun `access forbidden when no authority`() {
        webTestClient.get().uri("/prisoner-locations/prison/${wingZ.prisonId}")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.get().uri("/prisoner-locations/prison/${wingZ.prisonId}")
          .headers(setAuthorisation(roles = listOf()))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.get().uri("/prisoner-locations/prison/${wingZ.prisonId}")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class HappyPath {

      @Test
      fun `can retrieve a map of prisoners in cells within this prisonId`() {
        prisonerSearchMockServer.stubSearchByLocations(
          cell1N.prisonId,
          listOf(cell1N.getPathHierarchy(), cell1N.getPathHierarchy()),
          true,
        )

        webTestClient.get().uri("/prisoner-locations/prison/${cell1N.prisonId}")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """
            [
              {
                "cellLocation": "A-1-001",
                "prisoners": [
                  {
                    "prisonerNumber": "A0000AA",
                    "prisonId": "NMI",
                    "prisonName": "NMI",
                    "cellLocation": "A-1-001",
                    "firstName": "Firstname-0",
                    "lastName": "Surname-0",
                    "gender": "MALE"
                  },
                  {
                    "prisonerNumber": "A0001AA",
                    "prisonId": "NMI",
                    "prisonName": "NMI",
                    "cellLocation": "A-1-001",
                    "firstName": "Firstname-1",
                    "lastName": "Surname-1",
                    "gender": "MALE"
                }
            ]
          }
          ]
          """,
            JsonCompareMode.LENIENT,
          )
      }
    }
  }

  @DisplayName("GET /prisoner-locations for a virtual location")
  @Nested
  inner class VirtualLocationTest {

    @Test
    fun `can retrieve the prisoners in a virtual location by key`() {
      prisonerSearchMockServer.stubSearchByLocations(tap.prisonId, listOf("TAP"), true)

      webTestClient.get().uri("/prisoner-locations/key/${tap.getKey()}")
        .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
        .exchange()
        .expectStatus().isOk
        .expectBody().json(
          """
          [
            {
              "cellLocation": "TAP",
              "prisoners": [
                {
                  "prisonerNumber": "A0000AA",
                  "prisonId": "MDI",
                  "cellLocation": "TAP"
                }
              ]
            }
          ]
          """,
          JsonCompareMode.LENIENT,
        )
    }

    @Test
    fun `can retrieve the prisoners in a virtual location by id`() {
      prisonerSearchMockServer.stubSearchByLocations(tap.prisonId, listOf("TAP"), true)

      webTestClient.get().uri("/prisoner-locations/id/${tap.id}")
        .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
        .exchange()
        .expectStatus().isOk
        .expectBody()
        .jsonPath("$.length()").isEqualTo(1)
        .jsonPath("$[0].cellLocation").isEqualTo("TAP")
        .jsonPath("$[0].prisoners[0].prisonerNumber").isEqualTo("A0000AA")
    }
  }

  @Nested
  inner class PrisonerLocationKeyTest {
    @Nested
    inner class Security {

      @Test
      fun `access forbidden when no authority`() {
        webTestClient.get().uri("/prisoner-locations/key/${wingZ.getKey()}")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.get().uri("/prisoner-locations/prison/${wingZ.getKey()}")
          .headers(setAuthorisation(roles = listOf()))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.get().uri("/prisoner-locations/prison/${wingZ.getKey()}")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class HappyPath {

      @Test
      fun `can retrieve a map of prisoners in cells within this code`() {
        prisonerSearchMockServer.stubSearchByLocations(
          cell1N.prisonId,
          listOf(cell1N.getPathHierarchy(), cell1N.getPathHierarchy()),
          true,
        )

        webTestClient.get().uri("/prisoner-locations/key/${cell1N.getKey()}")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """
            [
              {
                "cellLocation": "A-1-001",
                "prisoners": [
                  {
                    "prisonerNumber": "A0000AA",
                    "prisonId": "NMI",
                    "prisonName": "NMI",
                    "cellLocation": "A-1-001",
                    "firstName": "Firstname-0",
                    "lastName": "Surname-0",
                    "gender": "MALE"
                  },
                  {
                    "prisonerNumber": "A0001AA",
                    "prisonId": "NMI",
                    "prisonName": "NMI",
                    "cellLocation": "A-1-001",
                    "firstName": "Firstname-1",
                    "lastName": "Surname-1",
                    "gender": "MALE"
                }
            ]
          }
          ]
          """,
            JsonCompareMode.LENIENT,
          )
      }
    }
  }

  @DisplayName("GET /prisoner-locations/prisoner/{prisonerNumber}")
  @Nested
  inner class PrisonerCurrentLocationTest {
    private val prisonerNumber = "A0100AA"

    @Nested
    inner class Security {

      @Test
      fun `access forbidden when no authority`() {
        webTestClient.get().uri("/prisoner-locations/prisoner/$prisonerNumber")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.get().uri("/prisoner-locations/prisoner/$prisonerNumber")
          .headers(setAuthorisation(roles = listOf()))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.get().uri("/prisoner-locations/prisoner/$prisonerNumber")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class Errors {

      @Test
      fun `bad request when the prisoner number is not valid`() {
        webTestClient.get().uri("/prisoner-locations/prisoner/NOT-A-NUMBER")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().isBadRequest
      }

      @Test
      fun `not found when Prisoner Search does not know the prisoner`() {
        prisonerSearchMockServer.stubGetPrisonerError(prisonerNumber, 404)

        webTestClient.get().uri("/prisoner-locations/prisoner/$prisonerNumber")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().isNotFound
          .expectBody()
          .jsonPath("$.userMessage").isEqualTo("Prisoner $prisonerNumber not found")
      }

      @Test
      fun `fails rather than reporting not found when Prisoner Search returns nothing`() {
        prisonerSearchMockServer.stubGetPrisonerEmpty(prisonerNumber)

        webTestClient.get().uri("/prisoner-locations/prisoner/$prisonerNumber")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().is5xxServerError
      }

      @Test
      fun `fails rather than reporting not found when Prisoner Search is failing`() {
        prisonerSearchMockServer.stubGetPrisonerError(prisonerNumber, 500)

        webTestClient.get().uri("/prisoner-locations/prisoner/$prisonerNumber")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().is5xxServerError
      }
    }

    @Nested
    inner class HappyPath {

      @Test
      fun `returns the cell a prisoner is in`() {
        prisonerSearchMockServer.stubGetPrisoner(
          PrisonerCellLocation(prisonerNumber, prisonId = cell1.prisonId, inOutStatus = "IN", cellLocation = cell1.getPathHierarchy()),
        )

        webTestClient.get().uri("/prisoner-locations/prisoner/$prisonerNumber")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """
            {
              "prisonerNumber": "$prisonerNumber",
              "prisonId": "MDI",
              "inOutStatus": "IN",
              "cellLocation": "Z-1-001",
              "locationId": "${cell1.id}",
              "locationKey": "MDI-Z-1-001",
              "locationType": "CELL"
            }
            """,
            JsonCompareMode.STRICT,
          )
      }

      @Test
      fun `returns a virtual location as an area`() {
        prisonerSearchMockServer.stubGetPrisoner(
          PrisonerCellLocation(prisonerNumber, prisonId = tap.prisonId, inOutStatus = "OUT", cellLocation = "TAP"),
        )

        webTestClient.get().uri("/prisoner-locations/prisoner/$prisonerNumber")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """
            {
              "prisonerNumber": "$prisonerNumber",
              "prisonId": "MDI",
              "inOutStatus": "OUT",
              "cellLocation": "TAP",
              "locationId": "${tap.id}",
              "locationKey": "MDI-TAP",
              "locationType": "AREA"
            }
            """,
            JsonCompareMode.STRICT,
          )
      }

      @Test
      fun `returns the stored type of a virtual location, as synced from NOMIS`() {
        cswap.locationType = LocationType.HOLDING_AREA
        repository.saveAndFlush(cswap)
        prisonerSearchMockServer.stubGetPrisoner(
          PrisonerCellLocation(prisonerNumber, prisonId = cswap.prisonId, inOutStatus = "IN", cellLocation = "CSWAP"),
        )

        webTestClient.get().uri("/prisoner-locations/prisoner/$prisonerNumber")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody()
          .jsonPath("$.locationKey").isEqualTo("${cswap.prisonId}-CSWAP")
          .jsonPath("$.locationType").isEqualTo("HOLDING_AREA")
      }

      @Test
      fun `returns no location for a prisoner who has been released`() {
        prisonerSearchMockServer.stubGetPrisoner(
          PrisonerCellLocation(prisonerNumber, prisonId = "OUT", inOutStatus = "OUT"),
        )

        webTestClient.get().uri("/prisoner-locations/prisoner/$prisonerNumber")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """
            {
              "prisonerNumber": "$prisonerNumber",
              "prisonId": "OUT",
              "inOutStatus": "OUT"
            }
            """,
            JsonCompareMode.STRICT,
          )
      }

      @Test
      fun `returns no location for a prisoner being transferred, whose other details are missing`() {
        prisonerSearchMockServer.stubGetPrisoner(PrisonerCellLocation(prisonerNumber, prisonId = "TRN"))

        webTestClient.get().uri("/prisoner-locations/prisoner/$prisonerNumber")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """
            {
              "prisonerNumber": "$prisonerNumber",
              "prisonId": "TRN"
            }
            """,
            JsonCompareMode.STRICT,
          )
      }

      @Test
      fun `returns the cell from Prisoner Search but no location when the cell is not known`() {
        prisonerSearchMockServer.stubGetPrisoner(
          PrisonerCellLocation(prisonerNumber, prisonId = cell1.prisonId, inOutStatus = "IN", cellLocation = "Z-9-999"),
        )

        webTestClient.get().uri("/prisoner-locations/prisoner/$prisonerNumber")
          .headers(setAuthorisation(roles = listOf("VIEW_PRISONER_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """
            {
              "prisonerNumber": "$prisonerNumber",
              "prisonId": "MDI",
              "inOutStatus": "IN",
              "cellLocation": "Z-9-999"
            }
            """,
            JsonCompareMode.STRICT,
          )
      }
    }
  }
}
