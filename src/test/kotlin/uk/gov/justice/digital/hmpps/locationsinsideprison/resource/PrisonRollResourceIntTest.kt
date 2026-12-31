package uk.gov.justice.digital.hmpps.locationsinsideprison.resource

import com.github.benmanes.caffeine.cache.AsyncCache
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.any
import com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.anyUrl
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.http.Fault
import com.github.tomakehurst.wiremock.stubbing.Scenario
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.CacheManager
import org.springframework.http.HttpStatus
import org.springframework.test.json.JsonCompareMode
import uk.gov.justice.digital.hmpps.locationsinsideprison.config.CacheConfiguration
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.CommonDataTestBase
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.PrisonConfigurationRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.PrisonDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.PrisonRollSummary
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.PrisonRollSummaryKey
import java.time.Duration

class PrisonRollResourceIntTest : CommonDataTestBase() {

  @Autowired
  private lateinit var prisonConfigurationRepository: PrisonConfigurationRepository

  @Autowired
  private lateinit var prisonRollSummaryCache: AsyncCache<PrisonRollSummaryKey, PrisonRollSummary>

  @Autowired
  private lateinit var cacheManager: CacheManager

  private fun stubPrisonRegister(vararg prisonIds: String) {
    cacheManager.getCache(CacheConfiguration.PRISON_NAMES_CACHE_NAME)?.clear()
    prisonRegisterMockServer.stubGetAllPrisons(
      prisonIds.map { PrisonDto(prisonId = it, prisonName = it, active = true, male = true, female = false, contracted = false, lthse = false) },
    )
  }

  @DisplayName("GET /prison/roll-count/{prisonId}")
  @Nested
  inner class PrisonRollCountTest {

    @Nested
    inner class Security {

      @Test
      fun `access forbidden when no authority`() {
        webTestClient.get().uri("/prison/roll-count/MDI")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.get().uri("/prison/roll-count/MDI")
          .headers(setAuthorisation(roles = listOf()))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.get().uri("/prison/roll-count/MDI")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class Validation {

      @Test
      fun `Bad request when try an invalid prison Id`() {
        webTestClient.get().uri("/prison/roll-count/XXX")
          .headers(setAuthorisation(roles = listOf("ESTABLISHMENT_ROLL")))
          .exchange()
          .expectStatus().isBadRequest
      }

      @Test
      fun `Not found when prison does not exist`() {
        stubPrisonRegister("MDI")
        prisonerSearchMockServer.stubNoPrisonersInPrison("XXI")
        personLocationMockServer.stubMovementsToday("XXI")

        webTestClient.get().uri("/prison/roll-count/XXI")
          .headers(setAuthorisation(roles = listOf("ESTABLISHMENT_ROLL")))
          .exchange()
          .expectStatus().isNotFound
      }

      @Test
      fun `a prison with nobody in it is still found`() {
        stubPrisonRegister("MDI")
        prisonerSearchMockServer.stubNoPrisonersInPrison("MDI")
        personLocationMockServer.stubMovementsToday("MDI")

        webTestClient.get().uri("/prison/roll-count/MDI")
          .headers(setAuthorisation(roles = listOf("ESTABLISHMENT_ROLL")))
          .exchange()
          .expectStatus().isOk
          .expectBody().jsonPath("numCurrentPopulation").isEqualTo(0)
      }
    }

    @Nested
    inner class HappyPath {

      @Test
      fun `can obtain a role count for NMI`() {
        prisonerSearchMockServer.stubAllPrisonersInPrison(cell1N.prisonId)
        personLocationMockServer.stubMovementsToday(cell1N.prisonId, arrived = 2, departed = 1, enRoute = 1)

        webTestClient.get().uri("/prison/roll-count/NMI")
          .headers(setAuthorisation(roles = listOf("ESTABLISHMENT_ROLL")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """ 
          {
            "prisonId": "NMI",
            "numUnlockRollToday": 6,
            "numCurrentPopulation": 7,
            "numArrivedToday": 2,
            "numInReception": 4,
            "numStillToArrive": 1,
            "numOutToday": 1,
            "numNoCellAllocated": 1,
            "totals": {
              "bedsInUse": 0,
              "currentlyInCell": 0,
              "currentlyOut": 0,
              "workingCapacity": 2,
              "netVacancies": 2,
              "outOfOrder": 0
            },
            "locations": [
              {
                "key": "NMI-A",
                "locationType": "WING",
                "locationCode": "A",
                "fullLocationPath": "A",
                "localName": "Wing A",
                "certified": true,
                "rollCount": {
                  "bedsInUse": 0,
                  "currentlyInCell": 0,
                  "currentlyOut": 0,
                  "workingCapacity": 2,
                  "netVacancies": 2,
                  "outOfOrder": 0
                },
                "subLocations": [
                  {
                    "key": "NMI-A-1",
                    "locationType": "LANDING",
                    "locationCode": "1",
                    "fullLocationPath": "A-1",
                    "localName": "Landing A",
                    "certified": true,
                    "rollCount": {
                      "bedsInUse": 0,
                      "currentlyInCell": 0,
                      "currentlyOut": 0,
                      "workingCapacity": 2,
                      "netVacancies": 2,
                      "outOfOrder": 0
                    }
                  }
                ]
              }
            ]
          }        
            """.trimIndent(),
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can obtain a role count for MDI sub-level`() {
        prisonerSearchMockServer.stubSearchByLocations(landingZ1.prisonId, landingZ1.cellLocations().map { it.getPathHierarchy() }, true)

        webTestClient.get().uri("/prison/roll-count/${landingZ1.prisonId}/cells-only/${landingZ1.id!!}")
          .headers(setAuthorisation(roles = listOf("ESTABLISHMENT_ROLL")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """ 
              {
              "locationHierarchy": [
                {
                  "id": "${wingZ.id!!}",
                  "prisonId": "MDI",
                  "code": "Z",
                  "type": "WING",
                  "pathHierarchy": "Z",
                  "level": 1
                },
                {
                  "id": "${landingZ1.id!!}",
                  "prisonId": "MDI",
                  "code": "1",
                  "type": "LANDING",
                  "pathHierarchy": "Z-1",
                  "level": 2
                }
              ],
                "totals": {
                  "bedsInUse": 2,
                  "currentlyInCell": 2,
                  "currentlyOut": 0,
                  "workingCapacity": 4,
                  "netVacancies": 3,
                  "outOfOrder": 0,
                  "cellsOvercrowded": 0,
                  "totalOvercrowded": 0
                },
                "locations": [
                  {
                    "key": "MDI-Z-1",
                    "locationType": "LANDING",
                    "locationCode": "1",
                    "fullLocationPath": "Z-1",
                    "localName": "Landing 1",
                    "certified": true,
                    "overcrowded": false,
                    "overcrowdedBy": 0,
                    "rollCount": {
                      "bedsInUse": 2,
                      "currentlyInCell": 2,
                      "currentlyOut": 0,
                      "workingCapacity": 4,
                      "netVacancies": 3,
                      "outOfOrder": 0,
                      "cellsOvercrowded": 0,
                      "totalOvercrowded": 0
                    },
                    "subLocations": [
                      {
                        "key": "MDI-Z-1-001",
                        "locationType": "CELL",
                        "locationCode": "001",
                        "fullLocationPath": "Z-1-001",
                        "localName": "001",
                        "certified": true,
                        "overcrowded": false,
                        "overcrowdedBy": 0,
                        "rollCount": {
                          "bedsInUse": 1,
                          "currentlyInCell": 1,
                          "currentlyOut": 0,
                          "workingCapacity": 2,
                          "netVacancies": 1,
                          "outOfOrder": 0,
                          "cellsOvercrowded": 0,
                          "totalOvercrowded": 0
                        }
                      },
                      {
                        "key": "MDI-Z-1-002",
                        "locationType": "CELL",
                        "locationCode": "002",
                        "fullLocationPath": "Z-1-002",
                        "localName": "002",
                        "certified": true,
                        "overcrowded": false,
                        "overcrowdedBy": 0,
                        "rollCount": {
                          "bedsInUse": 1,
                          "currentlyInCell": 1,
                          "currentlyOut": 0,
                          "workingCapacity": 2,
                          "netVacancies": 2,
                          "outOfOrder": 0,
                          "cellsOvercrowded": 0,
                          "totalOvercrowded": 0
                        }
                      },
                      {
                        "key": "MDI-Z-1-01S",
                        "locationType": "STORE",
                        "locationCode": "01S",
                        "fullLocationPath": "Z-1-01S",
                        "localName": "Store Room",
                        "certified": false,
                        "rollCount": {
                          "bedsInUse": 0,
                          "currentlyInCell": 0,
                          "currentlyOut": 0,
                          "workingCapacity": 0,
                          "netVacancies": 0,
                          "outOfOrder": 0
                        }
                      }
                    ]
                  }
                ]
              }
            """.trimIndent(),
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `reports overcrowding when cells hold more prisoners than their CNA`() {
        // Both active cells on Z-1 have a CNA of 2; stub 3 prisoners in each so each is overcrowded by 1
        prisonerSearchMockServer.stubSearchByLocations(
          landingZ1.prisonId,
          landingZ1.cellLocations().map { it.getPathHierarchy() },
          returnResult = true,
          numberOfPrisonersInCell = 3,
        )

        webTestClient.get().uri("/prison/roll-count/${landingZ1.prisonId}/cells-only/${landingZ1.id!!}")
          .headers(setAuthorisation(roles = listOf("ESTABLISHMENT_ROLL")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """
              {
                "totals": {
                  "cellsOvercrowded": 2,
                  "totalOvercrowded": 2
                },
                "locations": [
                  {
                    "key": "MDI-Z-1",
                    "locationType": "LANDING",
                    "overcrowded": true,
                    "overcrowdedBy": 2,
                    "rollCount": {
                      "cellsOvercrowded": 2,
                      "totalOvercrowded": 2
                    },
                    "subLocations": [
                      {
                        "key": "MDI-Z-1-001",
                        "locationType": "CELL",
                        "overcrowded": true,
                        "overcrowdedBy": 1,
                        "rollCount": {
                          "bedsInUse": 3,
                          "workingCapacity": 2,
                          "cellsOvercrowded": 1,
                          "totalOvercrowded": 1
                        }
                      },
                      {
                        "key": "MDI-Z-1-002",
                        "locationType": "CELL",
                        "overcrowded": true,
                        "overcrowdedBy": 1,
                        "rollCount": {
                          "bedsInUse": 3,
                          "workingCapacity": 2,
                          "cellsOvercrowded": 1,
                          "totalOvercrowded": 1
                        }
                      },
                      {
                        "key": "MDI-Z-1-01S",
                        "locationType": "STORE",
                        "overcrowded": false,
                        "overcrowdedBy": 0,
                        "rollCount": {
                          "cellsOvercrowded": 0,
                          "totalOvercrowded": 0
                        }
                      }
                    ]
                  }
                ]
              }
            """.trimIndent(),
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can obtain a role count for MDI`() {
        prisonerSearchMockServer.stubAllPrisonersInPrison(cell1.prisonId)
        personLocationMockServer.stubMovementsToday(cell1.prisonId, arrived = 1, departed = 2, enRoute = 2)

        webTestClient.get().uri("/prison/roll-count/MDI")
          .headers(setAuthorisation(roles = listOf("ESTABLISHMENT_ROLL")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """ 
            {
              "prisonId": "MDI",
              "numUnlockRollToday": 8,
              "numCurrentPopulation": 7,
              "numArrivedToday": 1,
              "numInReception": 4,
              "numStillToArrive": 2,
              "numOutToday": 2,
              "numNoCellAllocated": 1,
              "totals": {
                "bedsInUse": 2,
                "currentlyInCell": 1,
                "currentlyOut": 1,
                "workingCapacity": 4,
                "netVacancies": 3,
                "outOfOrder": 1
              },
              "locations": [
                {
                  "key": "MDI-B",
                  "locationType": "WING",
                  "locationCode": "B",
                  "fullLocationPath": "B",
                  "localName": "Wing B",
                  "certified": true,
                  "rollCount": {
                    "bedsInUse": 0,
                    "currentlyInCell": 0,
                    "currentlyOut": 0,
                    "workingCapacity": 0,
                    "netVacancies": 0,
                    "outOfOrder": 1
                  },
                  "subLocations": [
                    {
                      "key": "MDI-B-A",
                      "locationType": "LANDING",
                      "locationCode": "A",
                      "fullLocationPath": "B-A",
                      "localName": "Landing 1",
                      "certified": true,
                      "rollCount": {
                        "bedsInUse": 0,
                        "currentlyInCell": 0,
                        "currentlyOut": 0,
                        "workingCapacity": 0,
                        "netVacancies": 0,
                        "outOfOrder": 1
                      }
                    }
                  ]
                },
                {
                  "key": "MDI-Z",
                  "locationType": "WING",
                  "locationCode": "Z",
                  "fullLocationPath": "Z",
                  "localName": "Z",
                  "certified": true,
                  "rollCount": {
                    "bedsInUse": 2,
                    "currentlyInCell": 1,
                    "currentlyOut": 1,
                    "workingCapacity": 4,
                    "netVacancies": 3,
                    "outOfOrder": 0
                  },
                  "subLocations": [
                    {
                      "key": "MDI-Z-1",
                      "locationType": "LANDING",
                      "locationCode": "1",
                      "fullLocationPath": "Z-1",
                      "localName": "Landing 1",
                      "certified": true,
                      "rollCount": {
                        "bedsInUse": 2,
                        "currentlyInCell": 1,
                        "currentlyOut": 1,
                        "workingCapacity": 4,
                        "netVacancies": 3,
                        "outOfOrder": 0
                      }
                    },
                    {
                      "key": "MDI-Z-2",
                      "locationType": "LANDING",
                      "locationCode": "2",
                      "fullLocationPath": "Z-2",
                      "localName": "Landing 2",
                      "certified": false,
                      "rollCount": {
                        "bedsInUse": 0,
                        "currentlyInCell": 0,
                        "currentlyOut": 0,
                        "workingCapacity": 0,
                        "netVacancies": 0,
                        "outOfOrder": 0
                      }
                    }
                  ]
                }
              ]
            }      
            """.trimIndent(),
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can obtain a role count for MDI with num overnights`() {
        prisonerSearchMockServer.stubAllPrisonersInPrison(prisonId = cell1.prisonId)

        personLocationMockServer.stubMovementsToday(cell1.prisonId, arrived = 1, departed = 2, enRoute = 2)
        webTestClient.get().uri("/prison/roll-count/MDI")
          .headers(setAuthorisation(roles = listOf("ESTABLISHMENT_ROLL")))
          .exchange()
          .expectStatus().isOk
          .expectBody().jsonPath("$.numOvernights").isEqualTo(1)
      }

      @Test
      fun `can obtain a role count for MDI showing seg`() {
        prisonConfigurationRepository.findById("MDI").ifPresent {
          it.includeSegregationInRollCount = true
          prisonConfigurationRepository.save(it)
        }

        prisonerSearchMockServer.stubAllPrisonersInPrison(cell1.prisonId)
        personLocationMockServer.stubMovementsToday(cell1.prisonId, arrived = 1, departed = 2, enRoute = 2)

        webTestClient.get().uri("/prison/roll-count/MDI")
          .headers(setAuthorisation(roles = listOf("ESTABLISHMENT_ROLL")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """ 
            {
              "prisonId": "MDI",
              "numUnlockRollToday": 8,
              "numCurrentPopulation": 7,
              "numArrivedToday": 1,
              "numInReception": 4,
              "numStillToArrive": 2,
              "numOutToday": 2,
              "numNoCellAllocated": 1,
              "totals": {
                "bedsInUse": 2,
                "currentlyInCell": 1,
                "currentlyOut": 1,
                "workingCapacity": 4,
                "netVacancies": 2,
                "outOfOrder": 1
              },
              "locations": [
                {
                  "key": "MDI-B",
                  "locationType": "WING",
                  "locationCode": "B",
                  "fullLocationPath": "B",
                  "localName": "Wing B",
                  "certified": true,
                  "rollCount": {
                    "bedsInUse": 0,
                    "currentlyInCell": 0,
                    "currentlyOut": 0,
                    "workingCapacity": 0,
                    "netVacancies": 0,
                    "outOfOrder": 1
                  },
                  "subLocations": [
                    {
                      "key": "MDI-B-A",
                      "locationType": "LANDING",
                      "locationCode": "A",
                      "fullLocationPath": "B-A",
                      "localName": "Landing 1",
                      "certified": true,
                      "rollCount": {
                        "bedsInUse": 0,
                        "currentlyInCell": 0,
                        "currentlyOut": 0,
                        "workingCapacity": 0,
                        "netVacancies": 0,
                        "outOfOrder": 1
                      }
                    }
                  ]
                },
                {
                  "key": "MDI-Z",
                  "locationType": "WING",
                  "locationCode": "Z",
                  "fullLocationPath": "Z",
                  "localName": "Z",
                  "certified": true,
                  "rollCount": {
                    "bedsInUse": 2,
                    "currentlyInCell": 1,
                    "currentlyOut": 1,
                    "workingCapacity": 4,
                    "netVacancies": 2,
                    "outOfOrder": 0
                  },
                  "subLocations": [
                    {
                      "key": "MDI-Z-1",
                      "locationType": "LANDING",
                      "locationCode": "1",
                      "fullLocationPath": "Z-1",
                      "localName": "Landing 1",
                      "certified": true,
                      "rollCount": {
                        "bedsInUse": 2,
                        "currentlyInCell": 1,
                        "currentlyOut": 1,
                        "workingCapacity": 4,
                        "netVacancies": 2,
                        "outOfOrder": 0
                      }
                    },
                    {
                      "key": "MDI-Z-2",
                      "locationType": "LANDING",
                      "locationCode": "2",
                      "fullLocationPath": "Z-2",
                      "localName": "Landing 2",
                      "certified": false,
                      "rollCount": {
                        "bedsInUse": 0,
                        "currentlyInCell": 0,
                        "currentlyOut": 0,
                        "workingCapacity": 0,
                        "netVacancies": 0,
                        "outOfOrder": 0
                      }
                    }
                  ]
                }
              ]
            }      
            """.trimIndent(),
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can obtain a role count for MDI with cells`() {
        prisonerSearchMockServer.stubAllPrisonersInPrison(cell1.prisonId)
        personLocationMockServer.stubMovementsToday(cell1.prisonId, arrived = 1, departed = 2, enRoute = 2)

        webTestClient.get().uri("/prison/roll-count/MDI?include-cells=true")
          .headers(setAuthorisation(roles = listOf("ESTABLISHMENT_ROLL")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """ 
            {
              "prisonId": "MDI",
              "numUnlockRollToday": 8,
              "numCurrentPopulation": 7,
              "numArrivedToday": 1,
              "numInReception": 4,
              "numStillToArrive": 2,
              "numOutToday": 2,
              "numNoCellAllocated": 1,
              "totals": {
                "bedsInUse": 2,
                "currentlyInCell": 1,
                "currentlyOut": 1,
                "workingCapacity": 4,
                "netVacancies": 3,
                "outOfOrder": 1
              },
              "locations": [
                {
                  "key": "MDI-B",
                  "locationType": "WING",
                  "locationCode": "B",
                  "fullLocationPath": "B",
                  "localName": "Wing B",
                  "certified": true,
                  "rollCount": {
                    "bedsInUse": 0,
                    "currentlyInCell": 0,
                    "currentlyOut": 0,
                    "workingCapacity": 0,
                    "netVacancies": 0,
                    "outOfOrder": 1
                  },
                  "subLocations": [
                    {
                      "key": "MDI-B-A",
                      "locationType": "LANDING",
                      "locationCode": "A",
                      "fullLocationPath": "B-A",
                      "localName": "Landing 1",
                      "certified": true,
                      "rollCount": {
                        "bedsInUse": 0,
                        "currentlyInCell": 0,
                        "currentlyOut": 0,
                        "workingCapacity": 0,
                        "netVacancies": 0,
                        "outOfOrder": 1
                      }
                    }
                  ]
                },
                {
                  "key": "MDI-Z",
                  "locationType": "WING",
                  "locationCode": "Z",
                  "fullLocationPath": "Z",
                  "localName": "Z",
                  "certified": true,
                  "rollCount": {
                    "bedsInUse": 2,
                    "currentlyInCell": 1,
                    "currentlyOut": 1,
                    "workingCapacity": 4,
                    "netVacancies": 3,
                    "outOfOrder": 0
                  },
                  "subLocations": [
                    {
                      "key": "MDI-Z-1",
                      "locationType": "LANDING",
                      "locationCode": "1",
                      "fullLocationPath": "Z-1",
                      "localName": "Landing 1",
                      "certified": true,
                      "rollCount": {
                        "bedsInUse": 2,
                        "currentlyInCell": 1,
                        "currentlyOut": 1,
                        "workingCapacity": 4,
                        "netVacancies": 3,
                        "outOfOrder": 0
                      },
                      "subLocations": [
                        {
                          "key": "MDI-Z-1-001",
                          "locationType": "CELL",
                          "locationCode": "001",
                          "fullLocationPath": "Z-1-001",
                          "localName": "001",
                          "certified": true,
                          "rollCount": {
                            "bedsInUse": 1,
                            "currentlyInCell": 1,
                            "currentlyOut": 0,
                            "workingCapacity": 2,
                            "netVacancies": 1,
                            "outOfOrder": 0
                          }
                        },
                        {
                          "key": "MDI-Z-1-002",
                          "locationType": "CELL",
                          "locationCode": "002",
                          "fullLocationPath": "Z-1-002",
                          "localName": "002",
                          "certified": true,
                          "rollCount": {
                            "bedsInUse": 1,
                            "currentlyInCell": 0,
                            "currentlyOut": 1,
                            "workingCapacity": 2,
                            "netVacancies": 2,
                            "outOfOrder": 0
                          }
                        },
                        {
                          "key": "MDI-Z-1-01S",
                          "locationType": "STORE",
                          "locationCode": "01S",
                          "fullLocationPath": "Z-1-01S",
                          "localName": "Store Room",
                          "certified": false,
                          "rollCount": {
                            "bedsInUse": 0,
                            "currentlyInCell": 0,
                            "currentlyOut": 0,
                            "workingCapacity": 0,
                            "netVacancies": 0,
                            "outOfOrder": 0
                          }
                        }
                      ]
                    },
                    {
                      "key": "MDI-Z-2",
                      "locationType": "LANDING",
                      "locationCode": "2",
                      "fullLocationPath": "Z-2",
                      "localName": "Landing 2",
                      "certified": false,
                      "rollCount": {
                        "bedsInUse": 0,
                        "currentlyInCell": 0,
                        "currentlyOut": 0,
                        "workingCapacity": 0,
                        "netVacancies": 0,
                        "outOfOrder": 0
                      }
                    }
                  ]
                }
              ]
            }        
            """.trimIndent(),
            JsonCompareMode.LENIENT,
          )
      }
    }
  }

  @DisplayName("GET /prison/roll-count/{prisonId}/summary")
  @Nested
  inner class PrisonRollSummaryTest {

    @BeforeEach
    fun setUp() {
      prisonRollSummaryCache.synchronous().invalidateAll()
      prisonerSearchMockServer.resetAll()
      personLocationMockServer.resetAll()
    }

    @Nested
    inner class Security {

      @Test
      fun `access forbidden when no authority`() {
        webTestClient.get().uri("/prison/roll-count/MDI/summary")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.get().uri("/prison/roll-count/MDI/summary")
          .headers(setAuthorisation(roles = listOf()))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.get().uri("/prison/roll-count/MDI/summary")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class Validation {

      @Test
      fun `bad request for an invalid prison ID`() {
        getSummary("XXX").expectStatus().isBadRequest
      }

      @Test
      fun `not found when the prison does not exist`() {
        stubPrisonRegister("LEI")
        prisonerSearchMockServer.stubCountPrisonersCurrentlyIn("XXI", total = 0)
        personLocationMockServer.stubMovementsToday("XXI")

        repeat(2) { getSummary("XXI").expectStatus().isNotFound }
      }

      @Test
      fun `a prison with nobody in it is still found`() {
        stubPrisonRegister("LEI")
        prisonerSearchMockServer.stubCountPrisonersCurrentlyIn("LEI", total = 0)
        personLocationMockServer.stubMovementsToday("LEI")

        getSummary("LEI")
          .expectStatus().isOk
          .expectBody().jsonPath("numCurrentPopulation").isEqualTo(0)
      }
    }

    @Nested
    inner class HappyPath {

      @Test
      fun `returns the same figures as the full roll count`() {
        prisonerSearchMockServer.stubAllPrisonersInPrison("NMI")
        prisonerSearchMockServer.stubCountPrisonersCurrentlyIn("NMI", total = 7)
        personLocationMockServer.stubMovementsToday("NMI", arrived = 2, departed = 3, enRoute = 1)

        val expected = """
          {
            "prisonId": "NMI",
            "numUnlockRollToday": 8,
            "numCurrentPopulation": 7,
            "numArrivedToday": 2,
            "numOutToday": 3
          }
        """.trimIndent()

        getSummary("NMI")
          .expectStatus().isOk
          .expectBody().json(expected, JsonCompareMode.STRICT)

        webTestClient.get().uri("/prison/roll-count/NMI")
          .headers(setAuthorisation(roles = listOf("ESTABLISHMENT_ROLL")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(expected, JsonCompareMode.LENIENT)
      }

      @Test
      fun `works for a prison with no locations in this service, and asks other services only once`() {
        prisonerSearchMockServer.stubCountPrisonersCurrentlyIn("BXI", total = 592)
        personLocationMockServer.stubMovementsToday("BXI", arrived = 4, departed = 1, enRoute = 0)

        repeat(3) {
          getSummary("BXI")
            .expectStatus().isOk
            .expectBody()
            .jsonPath("numCurrentPopulation").isEqualTo(592)
            .jsonPath("numUnlockRollToday").isEqualTo(589)
        }

        prisonerSearchMockServer.verify(1, postRequestedFor(urlPathEqualTo("/attribute-search")))
        personLocationMockServer.verify(1, anyRequestedFor(anyUrl()))
      }
    }

    @Nested
    inner class WhenConnectionsAreDropped {

      @Test
      fun `still returns the figures when both services drop a connection`() {
        prisonerSearchMockServer.stubCountPrisonersCurrentlyIn("LEI", total = 1000)
        personLocationMockServer.stubMovementsToday("LEI")
        listOf(prisonerSearchMockServer, personLocationMockServer).forEach { it.dropFirstConnection() }

        getSummary("LEI")
          .expectStatus().isOk
          .expectBody().jsonPath("numCurrentPopulation").isEqualTo(1000)

        prisonerSearchMockServer.verify(2, postRequestedFor(urlPathEqualTo("/attribute-search")))
        personLocationMockServer.verify(2, anyRequestedFor(anyUrl()))
      }

      private fun WireMockServer.dropFirstConnection() = stubFor(
        any(anyUrl()).inScenario("dropped connection").whenScenarioStateIs(Scenario.STARTED).willSetStateTo("dropped")
          .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)),
      )
    }

    @Nested
    inner class WhenPrisonerSearchHasProblems {

      @BeforeEach
      fun setUp() {
        personLocationMockServer.stubMovementsToday("LEI")
      }

      @Test
      fun `gives up before the DPS home page does if Prisoner Search is slow`() {
        prisonerSearchMockServer.stubCountPrisonersCurrentlyIn("LEI", total = 1000, delay = Duration.ofSeconds(4))

        getSummary("LEI")
          .expectStatus().isEqualTo(HttpStatus.GATEWAY_TIMEOUT)
          .expectBody().jsonPath("userMessage").isEqualTo("Roll count summary for LEI is not available")
      }

      @Test
      fun `a response without a total is an error, not an empty prison`() {
        prisonerSearchMockServer.stubCountPrisonersCurrentlyIn("LEI", total = null)

        getSummary("LEI").expectStatus().is5xxServerError
      }
    }

    @Nested
    inner class WhenPersonLocationHasProblems {

      @ParameterizedTest
      @ValueSource(
        strings = [
          """{"departed": 5, "enRoute": 0}""",
          """{"arrived": 5, "enRoute": 0}""",
          """{"arrived": 5, "departed": 5}""",
          """{"arrived": 5, "departed": null, "enRoute": 0}""",
          "",
        ],
      )
      fun `a response without one of the figures is an error, not a prison with no movements`(body: String) {
        prisonerSearchMockServer.stubCountPrisonersCurrentlyIn("LEI", total = 1000)
        personLocationMockServer.stubMovementsToday("LEI", body)

        getSummary("LEI").expectStatus().is5xxServerError
      }
    }

    private fun getSummary(prisonId: String) = webTestClient.get().uri("/prison/roll-count/$prisonId/summary")
      .headers(setAuthorisation(roles = listOf("ESTABLISHMENT_ROLL")))
      .exchange()
  }
}
