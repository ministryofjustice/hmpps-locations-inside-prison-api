package uk.gov.justice.digital.hmpps.locationsinsideprison.resource

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.test.json.JsonCompareMode
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CreateNonResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CreateOrUpdateNonResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.DerivedLocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.Location
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PatchNonResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PatchResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.CommonDataTestBase
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.EXPECTED_USERNAME
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LocationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.NonResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.NonResidentialLocationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ServiceType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.buildNonResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.AlignChildrenToParentNameReport
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.AlignmentAction
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.AlignmentStep
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.TidyLocalNameAction
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.TidyLocalNamesReport
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.generateNonResidentialCode
import uk.gov.justice.hmpps.test.kotlin.auth.WithMockAuthUser
import java.util.UUID

@WithMockAuthUser(username = EXPECTED_USERNAME)
class LocationNonResidentialResourceTest : CommonDataTestBase() {

  @DisplayName("POST /locations/non-residential/{prisonId}")
  @Nested
  inner class CreateSimpleNonResidentialLocationTest {

    lateinit var classroom1: NonResidentialLocation

    @BeforeEach
    fun setUp() {
      classroom1 = repository.save(
        buildNonResidentialLocation(
          localName = "Classroom One",
          serviceTypes = setOf(ServiceType.PROGRAMMES_AND_ACTIVITIES),
        ),
      )
      repository.save(
        buildNonResidentialLocation(
          localName = "Old Visit Room",
          serviceTypes = setOf(ServiceType.VIDEO_LINK),
          status = LocationStatus.ARCHIVED,
        ),
      )
    }
    var createReq = CreateOrUpdateNonResidentialLocationRequest(
      localName = "Adjudication Room",
      servicesUsingLocation = setOf(ServiceType.HEARING_LOCATION, ServiceType.INTERNAL_MOVEMENTS),
    )

    @Nested
    inner class Security {
      @Test
      fun `access forbidden when no authority`() {
        webTestClient.post().uri("/locations/non-residential/MDI")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.post().uri("/locations/non-residential/MDI")
          .headers(setAuthorisation(roles = listOf()))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createReq))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.post().uri("/locations/non-residential/MDI")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createReq))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with right role, wrong scope`() {
        webTestClient.post().uri("/locations/non-residential/MDI")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS"), scopes = listOf("read")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createReq))
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class Validation {
      @Test
      fun `access client error bad data`() {
        webTestClient.post().uri("/locations/non-residential/MDIl")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue("""{"localName": null }""")
          .exchange()
          .expectStatus().is4xxClientError
      }

      @Test
      fun `duplicate location is rejected`() {
        webTestClient.post().uri("/locations/non-residential/MDI")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createReq.copy(localName = classroom1.localName!!)))
          .exchange()
          .expectStatus().is4xxClientError
      }
    }

    @Nested
    inner class HappyPath {
      @Test
      fun `can create details of a location`() {
        webTestClient.post().uri("/locations/non-residential/MDI")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createReq.copy(localName = "BVL Room 2", servicesUsingLocation = setOf(ServiceType.VIDEO_LINK, ServiceType.INTERNAL_MOVEMENTS))))
          .exchange()
          .expectStatus().isCreated
          .expectBody().json(
            // language=json
            """ 
             {
              "prisonId": "MDI",
              "key": "MDI-BVLRM21",
              "localName": "Bvl Room 2",
              "code": "BVLRM21",
              "pathHierarchy": "BVLRM21",
              "locationType": "VIDEO_LINK",
              "permanentlyInactive": false,
              "usedByGroupedServices": [
                "VIDEO_LINK_APPOINTMENTS",
                "INTERNAL_MOVEMENTS"
              ],
              "usedByServices": [
                "VIDEO_LINK",
                "INTERNAL_MOVEMENTS"
              ],
              "status": "ACTIVE",
              "level": 1
            }
          """,
            JsonCompareMode.LENIENT,
          )

        val newKey = "MDI-${generateNonResidentialCode("MDI", "BVL Room 2")}"

        getDomainEvents(1).let {
          assertThat(it).hasSize(1)
          assertThat(it.map { message -> message.eventType to message.additionalInformation?.key }).containsExactlyInAnyOrder(
            "location.inside.prison.created" to newKey,
          )
        }
      }

      @Test
      fun `creating a hearing location sets the adjudication room location type`() {
        webTestClient.post().uri("/locations/non-residential/MDI")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createReq.copy(localName = "Adj Room 2")))
          .exchange()
          .expectStatus().isCreated
          .expectBody().json(
            // language=json
            """
             {
              "localName": "Adj Room 2",
              "locationType": "ADJUDICATION_ROOM",
              "usedByServices": [
                "HEARING_LOCATION",
                "INTERNAL_MOVEMENTS"
              ]
            }
          """,
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `adjudications takes precedence over video link when both services are used`() {
        webTestClient.post().uri("/locations/non-residential/MDI")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createReq.copy(localName = "Adj Bvl Room", servicesUsingLocation = setOf(ServiceType.VIDEO_LINK, ServiceType.HEARING_LOCATION))))
          .exchange()
          .expectStatus().isCreated
          .expectBody().json(
            // language=json
            """{ "locationType": "ADJUDICATION_ROOM" }""",
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `creating a location with no type mapped services defaults to the location type`() {
        webTestClient.post().uri("/locations/non-residential/MDI")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createReq.copy(localName = "Visits Room 9", servicesUsingLocation = setOf(ServiceType.OFFICIAL_VISITS))))
          .exchange()
          .expectStatus().isCreated
          .expectBody().json(
            // language=json
            """{ "locationType": "LOCATION" }""",
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can create details of a location with old archived name`() {
        webTestClient.post().uri("/locations/non-residential/MDI")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createReq.copy(localName = "Old Visit Room")))
          .exchange()
          .expectStatus().isCreated
      }
    }
  }

  @DisplayName("PUT /locations/non-residential/{id}")
  @Nested
  inner class UpdateNonResidentialLocationTest {

    lateinit var classroom2: NonResidentialLocation
    lateinit var inactiveClassroom3: NonResidentialLocation

    @BeforeEach
    fun setUp() {
      classroom2 = repository.save(
        buildNonResidentialLocation(
          localName = "CLASSROOM TWO",
          serviceTypes = setOf(ServiceType.PROGRAMMES_AND_ACTIVITIES),
        ),
      )
      inactiveClassroom3 = repository.save(
        buildNonResidentialLocation(
          localName = "Inactive Classroom Three",
          serviceTypes = setOf(ServiceType.PROGRAMMES_AND_ACTIVITIES),
          status = LocationStatus.INACTIVE,
        ),
      )
      repository.save(
        buildNonResidentialLocation(
          localName = "Old Visit Room",
          serviceTypes = setOf(ServiceType.VIDEO_LINK),
          status = LocationStatus.ARCHIVED,
        ),
      )
    }

    var updateReq = CreateOrUpdateNonResidentialLocationRequest(
      localName = "VISIT ROOM",
      servicesUsingLocation = setOf(ServiceType.OFFICIAL_VISITS),
    )

    @Nested
    inner class Security {
      @Test
      fun `access forbidden when no authority`() {
        webTestClient.put().uri("/locations/non-residential/${visitRoom.id}")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.put().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf()))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(updateReq))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.put().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(updateReq))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with right role, wrong scope`() {
        webTestClient.put().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS"), scopes = listOf("read")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(updateReq))
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class Validation {
      @Test
      fun `access client error bad data`() {
        webTestClient.put().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue("""{"localName": ""}""")
          .exchange()
          .expectStatus().is4xxClientError
      }

      @Test
      fun `Duplicate local name is rejected`() {
        webTestClient.put().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(updateReq.copy(localName = "Adjudication Room", servicesUsingLocation = setOf(ServiceType.HEARING_LOCATION)))
          .exchange()
          .expectStatus().is4xxClientError
      }
    }

    @Nested
    inner class HappyPath {

      @Test
      fun `re-saving a hearing location that was flattened to LOCATION restores the adjudication room type`() {
        // a room left as LOCATION by the previous defaulting behaviour, still used for hearings
        val flattenedRoom = repository.save(
          buildNonResidentialLocation(
            localName = "Flattened Adj Room",
            locationType = LocationType.LOCATION,
            serviceTypes = setOf(ServiceType.HEARING_LOCATION),
          ),
        )

        webTestClient.put().uri("/locations/non-residential/${flattenedRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(updateReq.copy(localName = null, servicesUsingLocation = setOf(ServiceType.HEARING_LOCATION)))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """{ "locationType": "ADJUDICATION_ROOM" }""",
            JsonCompareMode.LENIENT,
          )

        getDomainEvents(1).let {
          assertThat(it.map { message -> message.eventType to message.additionalInformation?.key }).containsExactlyInAnyOrder(
            "location.inside.prison.amended" to flattenedRoom.getKey(),
          )
        }
      }

      @Test
      fun `updating a hearing location keeps the adjudication room location type`() {
        val adjRoom = repository.save(
          buildNonResidentialLocation(
            localName = "Adj Room Four",
            locationType = LocationType.ADJUDICATION_ROOM,
            serviceTypes = setOf(ServiceType.HEARING_LOCATION),
          ),
        )

        webTestClient.put().uri("/locations/non-residential/${adjRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(updateReq.copy(localName = "Adj Room Four Renamed", servicesUsingLocation = setOf(ServiceType.HEARING_LOCATION, ServiceType.INTERNAL_MOVEMENTS)))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """{ "locationType": "ADJUDICATION_ROOM" }""",
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `updating a location does not overwrite a location type no service maps to`() {
        val visitsRoom = repository.save(
          buildNonResidentialLocation(
            localName = "Visits Room Four",
            locationType = LocationType.VISITS,
            serviceTypes = setOf(ServiceType.OFFICIAL_VISITS),
          ),
        )

        webTestClient.put().uri("/locations/non-residential/${visitsRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(updateReq.copy(localName = "Visits Room Four Renamed", servicesUsingLocation = setOf(ServiceType.OFFICIAL_VISITS, ServiceType.INTERNAL_MOVEMENTS)))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """{ "locationType": "VISITS" }""",
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can deactivate a location`() {
        // update classroom 2 to classroom 3
        webTestClient.put().uri("/locations/non-residential/${classroom2.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(updateReq.copy(active = false, localName = "Classroom Two made inactive"))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
          {
            "key": "${classroom2.getKey()}",
            "status": "INACTIVE"
          }
        """,
            JsonCompareMode.LENIENT,
          )

        getDomainEvents(1).let {
          assertThat(it.map { message -> message.eventType to message.additionalInformation?.key }).containsExactlyInAnyOrder(
            "location.inside.prison.amended" to classroom2.getKey(),
          )
        }
      }

      @Test
      fun `can reactivate a location`() {
        // update classroom 2 to classroom 3
        webTestClient.put().uri("/locations/non-residential/${inactiveClassroom3.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(updateReq.copy(localName = null, active = true))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
          {
            "key": "${inactiveClassroom3.getKey()}",
            "status": "ACTIVE"
          }
        """,
            JsonCompareMode.LENIENT,
          )

        getDomainEvents(1).let {
          assertThat(it.map { message -> message.eventType to message.additionalInformation?.key }).containsExactlyInAnyOrder(
            "location.inside.prison.amended" to inactiveClassroom3.getKey(),
          )
        }
      }

      @Test
      fun `local name can be reused`() {
        // update classroom 2 to classroom 3
        webTestClient.put().uri("/locations/non-residential/${classroom2.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(updateReq.copy(localName = "Classroom Three"))
          .exchange()
          .expectStatus().isOk

        webTestClient.post().uri("/locations/non-residential/MDI")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(updateReq.copy(localName = classroom2.localName!!)))
          .exchange()
          .expectStatus().isCreated

        val newKey = "MDI-${generateNonResidentialCode("MDI", classroom2.localName!!, checksumDigits = 3, maxSize = 9)}"
        getDomainEvents(2).let {
          assertThat(it).hasSize(2)
          assertThat(it.map { message -> message.eventType to message.additionalInformation?.key }).containsExactlyInAnyOrder(
            "location.inside.prison.amended" to classroom2.getKey(),
            "location.inside.prison.created" to newKey,
          )
        }
      }

      @Test
      fun `local name can be reused when a location is archived`() {
        // update classroom 2 to classroom 3
        webTestClient.put().uri("/locations/non-residential/${classroom2.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(updateReq.copy(localName = "Old Visit Room"))
          .exchange()
          .expectStatus().isOk
      }

      @Test
      fun `can update details of the local name of a non-residential location`() {
        webTestClient.put().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(
            jsonString(
              updateReq.copy(localName = "Visit Room 2"),
            ),
          )
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
        {
          "prisonId": "MDI",
          "localName": "Visit Room 2",
          "code": "VISIT",
          "pathHierarchy": "Z-VISIT",
          "locationType": "VISITS",
          "permanentlyInactive": false,
          "usedByGroupedServices": [
            "OFFICIAL_VISITS"
          ],
          "usedByServices": [
            "OFFICIAL_VISITS"
          ],
          "status": "ACTIVE",
          "level": 2,
          "key": "MDI-Z-VISIT"
        }
        """,
            JsonCompareMode.LENIENT,
          )

        getDomainEvents(1).let {
          assertThat(it).hasSize(1)
          assertThat(it.map { message -> message.eventType to message.additionalInformation?.key }).containsExactlyInAnyOrder(
            "location.inside.prison.amended" to visitRoom.getKey(),
          )
        }

        webTestClient.get().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """
            {
              "prisonId": "MDI",
              "localName": "Visit Room 2",
              "code": "VISIT",
              "pathHierarchy": "Z-VISIT",
              "locationType": "VISITS",
              "permanentlyInactive": false,
              "usedByGroupedServices": [
                "OFFICIAL_VISITS"
              ],
              "usedByServices": [
                "OFFICIAL_VISITS"
              ],
              "status": "ACTIVE",
              "level": 2,
              "key": "MDI-Z-VISIT"
            }
            """.trimIndent(),
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can remove details of a locations of used by service`() {
        webTestClient.put().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(updateReq.copy(localName = null, servicesUsingLocation = emptySet())))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
            {
              "prisonId": "MDI",
              "localName": "Visit Room",
              "code": "VISIT",
              "pathHierarchy": "Z-VISIT",
              "locationType": "VISITS",
              "permanentlyInactive": false,
              "usedByGroupedServices": [],
              "usedByServices": [],
              "status": "ACTIVE",
              "level": 2,
              "key": "MDI-Z-VISIT"
            }
        """,
            JsonCompareMode.LENIENT,
          )

        getDomainEvents(1).let {
          assertThat(it).hasSize(1)
          assertThat(it.map { message -> message.eventType to message.additionalInformation?.key }).containsExactlyInAnyOrder(
            "location.inside.prison.amended" to visitRoom.getKey(),
          )
        }

        webTestClient.get().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
            {
              "prisonId": "MDI",
              "localName": "Visit Room",
              "code": "VISIT",
              "pathHierarchy": "Z-VISIT",
              "locationType": "VISITS",
              "permanentlyInactive": false,
              "usedByGroupedServices": [],
              "usedByServices": [],
              "status": "ACTIVE",
              "level": 2,
              "key": "MDI-Z-VISIT"
            } 
        """,
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can remove details of a locations of used by service in parent but not update usages`() {
        val parentNonRes = repository.save(
          buildNonResidentialLocation(
            prisonId = "MDI",
            pathHierarchy = "PARENT",
            localName = "Parent Location",
            locationType = LocationType.LOCATION,
            serviceTypes = setOf(ServiceType.APPOINTMENT),
          ),
        )
        val childNonRes = repository.save(
          buildNonResidentialLocation(
            prisonId = "MDI",
            pathHierarchy = "PARENT-CHILD",
            localName = "Child Location",
            locationType = LocationType.LOCATION,
            serviceTypes = setOf(ServiceType.APPOINTMENT),
          ),
        )
        parentNonRes.addChildLocation(childNonRes)
        repository.saveAndFlush(parentNonRes)

        webTestClient.get().uri("/locations/${parentNonRes.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
            {
              "key": "${parentNonRes.getKey()}",
              "localName": "${parentNonRes.localName}",
              "code": "${parentNonRes.code}",
              "pathHierarchy": "${parentNonRes.getPathHierarchy()}",
              "usage": [
                {
                  "usageType": "APPOINTMENT"
                }
              ],
              "servicesUsingLocation": [
                {
                  "serviceType": "APPOINTMENT",
                  "serviceFamilyType": "ACTIVITIES_APPOINTMENTS"
                }
              ],
              "status": "ACTIVE",
              "level": 1
            }
        """,
            JsonCompareMode.LENIENT,
          )

        webTestClient.put().uri("/locations/non-residential/${parentNonRes.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(updateReq.copy(localName = null, servicesUsingLocation = emptySet())))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
            {
              "key": "${parentNonRes.getKey()}",
              "localName": "${parentNonRes.localName}",
              "code": "${parentNonRes.code}",
              "pathHierarchy": "${parentNonRes.getPathHierarchy()}",
              "usedByGroupedServices": [],
              "usedByServices": [],
              "status": "ACTIVE",
              "level": 1,
              "isLeafLevel": false
            }
        """,
            JsonCompareMode.LENIENT,
          )

        webTestClient.get().uri("/locations/${parentNonRes.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
            {
              "key": "${parentNonRes.getKey()}",
              "localName": "${parentNonRes.localName}",
              "code": "${parentNonRes.code}",
              "pathHierarchy": "${parentNonRes.getPathHierarchy()}",
              "usage": [
                {
                  "usageType": "APPOINTMENT"
                }
              ],
              "servicesUsingLocation": [
              ],
              "status": "ACTIVE",
              "level": 1
            }
        """,
            JsonCompareMode.LENIENT,
          )

        getDomainEvents(1).let {
          assertThat(it).hasSize(1)
          assertThat(it.map { message -> message.eventType to message.additionalInformation?.key }).containsExactlyInAnyOrder(
            "location.inside.prison.amended" to parentNonRes.getKey(),
          )
        }
      }

      @Test
      fun `can set internal movement using service type`() {
        webTestClient.put().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(updateReq.copy(servicesUsingLocation = setOf(ServiceType.INTERNAL_MOVEMENTS))))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
          {
            "prisonId": "MDI",
            "localName": "Visit Room",
            "code": "VISIT",
            "pathHierarchy": "Z-VISIT",
            "locationType": "VISITS",
            "permanentlyInactive": false,
            "usedByGroupedServices": [
              "INTERNAL_MOVEMENTS"
            ],
            "usedByServices": [
              "INTERNAL_MOVEMENTS"
            ],
            "status": "ACTIVE",
            "level": 2,
            "key": "MDI-Z-VISIT"
          }
        """,
            JsonCompareMode.LENIENT,
          )

        getDomainEvents(1).let {
          assertThat(it).hasSize(1)
          assertThat(it.map { message -> message.eventType to message.additionalInformation?.key }).containsExactlyInAnyOrder(
            "location.inside.prison.amended" to visitRoom.getKey(),
          )
        }

        webTestClient.get().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
               {
                "prisonId": "MDI",
                "localName": "Visit Room",
                "code": "VISIT",
                "pathHierarchy": "Z-VISIT",
                "locationType": "VISITS",
                "permanentlyInactive": false,
                "usedByGroupedServices": [
                  "INTERNAL_MOVEMENTS"
                ],
                "usedByServices": [
                  "INTERNAL_MOVEMENTS"
                ],
                "status": "ACTIVE",
                "level": 2,
                "key": "MDI-Z-VISIT"
              }
        """,
            JsonCompareMode.LENIENT,
          )
      }
    }
  }

  @DisplayName("POST /locations/non-residential")
  @Nested
  inner class CreateNonResidentialLocationTest {
    var createNonResidentialLocationRequest = CreateNonResidentialLocationRequest(
      prisonId = "MDI",
      code = "ADJ",
      locationType = NonResidentialLocationType.ADJUDICATION_ROOM,
      localName = "Adjudication Room",
      servicesUsingLocation = setOf(ServiceType.HEARING_LOCATION, ServiceType.INTERNAL_MOVEMENTS),
    )

    @Nested
    inner class Security {
      @Test
      fun `access forbidden when no authority`() {
        webTestClient.post().uri("/locations/non-residential")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.post().uri("/locations/non-residential")
          .headers(setAuthorisation(roles = listOf()))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createNonResidentialLocationRequest))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.post().uri("/locations/non-residential")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createNonResidentialLocationRequest))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with right role, wrong scope`() {
        webTestClient.post().uri("/locations/non-residential")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS"), scopes = listOf("read")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createNonResidentialLocationRequest))
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class Validation {
      @Test
      fun `access client error bad data`() {
        webTestClient.post().uri("/locations/non-residential")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue("""{"code": ""}""")
          .exchange()
          .expectStatus().is4xxClientError
      }

      @Test
      fun `duplicate location is rejected`() {
        webTestClient.post().uri("/locations/non-residential")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createNonResidentialLocationRequest.copy(code = "VISIT", parentId = wingZ.id)))
          .exchange()
          .expectStatus().is4xxClientError
      }
    }

    @Nested
    inner class HappyPath {
      @Test
      fun `can create details of a location`() {
        webTestClient.post().uri("/locations/non-residential")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(createNonResidentialLocationRequest.copy(parentId = wingZ.id)))
          .exchange()
          .expectStatus().isCreated
          .expectBody().json(
            // language=json
            """ 
             {
              "prisonId": "MDI",
              "code": "ADJ",
              "pathHierarchy": "Z-ADJ",
              "locationType": "${createNonResidentialLocationRequest.locationType}",
              "active": true,
              "key": "MDI-Z-ADJ",
              "internalMovementAllowed": true,
              "localName": "${createNonResidentialLocationRequest.localName}",
              "usage": [
                {
                  "usageType": "ADJUDICATION_HEARING",
                  "capacity": 99,
                  "sequence": 99
                },
                {
                  "usageType": "MOVEMENT",
                  "capacity": 99,
                  "sequence": 99
                }
              ],
              "servicesUsingLocation": [
                {
                  "serviceType": "HEARING_LOCATION",
                  "serviceFamilyType": "ADJUDICATIONS"
                },
                {
                  "serviceType": "INTERNAL_MOVEMENTS",
                  "serviceFamilyType": "INTERNAL_MOVEMENTS"
                }
              ]
            }
          """,
            JsonCompareMode.LENIENT,
          )

        getDomainEvents(2).let {
          assertThat(it).hasSize(2)
          assertThat(it.map { message -> message.eventType to message.additionalInformation?.key }).containsExactlyInAnyOrder(
            "location.inside.prison.created" to "MDI-Z-ADJ",
            "location.inside.prison.amended" to "MDI-Z",
          )
        }
      }
    }
  }

  @DisplayName("PATCH /locations/non-residential/{id}")
  @Nested
  inner class PatchLocationTest {
    val changeCode = PatchResidentialLocationRequest(
      code = "3",
    )

    val changeService = PatchNonResidentialLocationRequest(
      code = "MEDICAL",
      locationType = NonResidentialLocationType.APPOINTMENTS,
      servicesUsingLocation = setOf(ServiceType.APPOINTMENT),
    )

    val removeService = PatchNonResidentialLocationRequest(
      servicesUsingLocation = emptySet(),
    )

    val addInternalMovement = PatchNonResidentialLocationRequest(
      servicesUsingLocation = setOf(ServiceType.INTERNAL_MOVEMENTS),
    )

    @Nested
    inner class Security {
      @Test
      fun `access forbidden when no authority`() {
        webTestClient.patch().uri("/locations/non-residential/${landingZ1.id}")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.patch().uri("/locations/non-residential/${landingZ1.id}")
          .headers(setAuthorisation(roles = listOf()))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(changeCode))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.patch().uri("/locations/non-residential/${landingZ1.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(changeCode))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with right role, wrong scope`() {
        webTestClient.patch().uri("/locations/non-residential/${landingZ1.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS"), scopes = listOf("read")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(changeCode))
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class Validation {
      @Test
      fun `access client error bad data`() {
        webTestClient.patch().uri("/locations/non-residential/${landingZ1.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue("""{"code": ""}""")
          .exchange()
          .expectStatus().is4xxClientError
      }

      @Test
      fun `cannot update to existing location`() {
        webTestClient.patch().uri("/locations/non-residential/${adjRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(changeCode.copy(code = "VISIT", parentId = wingZ.id))
          .exchange()
          .expectStatus().is4xxClientError
      }
    }

    @Nested
    inner class HappyPath {

      @Test
      fun `can update details of a locations non-res usage`() {
        webTestClient.patch().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(
            jsonString(
              PatchNonResidentialLocationRequest(
                servicesUsingLocation = setOf(ServiceType.PROGRAMMES_AND_ACTIVITIES),
              ),
            ),
          )
          .exchange()
          .expectStatus().isOk

        webTestClient.patch().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(changeService))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
             {
              "prisonId": "MDI",
              "code": "MEDICAL",
              "pathHierarchy": "Z-MEDICAL",
              "locationType": "APPOINTMENTS",
              "active": true,
              "key": "MDI-Z-MEDICAL",
              "servicesUsingLocation": [
              {
                "serviceType": "APPOINTMENT",
                "serviceFamilyType": "ACTIVITIES_APPOINTMENTS"
                }
              ],
              "usage": [
                {
                  "usageType": "APPOINTMENT",
                  "capacity": 99,
                  "sequence": 99
                },
                {
                  "usageType": "PROPERTY",
                  "capacity": 10,
                  "sequence": 99
                },
                {
                  "usageType": "OTHER",
                  "capacity": 10,
                  "sequence": 99
                }
              ]
            }
          """,
            JsonCompareMode.LENIENT,
          )

        webTestClient.get().uri("/locations/${visitRoom.id}?includeHistory=true")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """
               {
                 "key": "MDI-Z-MEDICAL",
                 "servicesUsingLocation": [
                  {
                    "serviceType": "APPOINTMENT",
                    "serviceFamilyType": "ACTIVITIES_APPOINTMENTS"
                    }
                  ],
                 "usage": [
                   {
                     "usageType": "APPOINTMENT",
                     "capacity": 99,
                     "sequence": 99
                   },
                   {
                    "usageType": "PROPERTY",
                    "capacity": 10,
                    "sequence": 99
                  },
                  {
                    "usageType": "OTHER",
                    "capacity": 10,
                    "sequence": 99
                  }
                 ],
                 "changeHistory": [
                   {
                     "attribute": "Location",
                     "oldValues": ["Z-VISIT"],
                     "newValues": ["Z-MEDICAL"]
                   },
                   {
                     "attribute": "Location type",
                     "oldValues": ["Visits"],
                     "newValues": ["Appointments"]
                   },
                   {
                     "transactionType": "LOCATION_UPDATE_NON_RESI",
                     "attribute": "Use by service",
                     "oldValues": [
                       "Programmes and activities"
                     ],
                     "newValues": [
                       "Appointments"
                     ]
                   },
                   {
                     "transactionType": "LOCATION_UPDATE_NON_RESI",
                     "attribute": "Usage",
                     "oldValues": [
                       "Programmes/activities"
                     ],
                     "newValues": [
                       "Appointment"
                     ]
                   },
                   {
                     "transactionType": "LOCATION_UPDATE_NON_RESI",
                     "attribute": "Non residential capacity",
                     "newValues": [
                       "99"
                     ]
                   },
                   {
                     "transactionType": "LOCATION_UPDATE_NON_RESI",
                     "attribute": "Use by service",
                     "oldValues": [
                       "Official visits"
                     ],
                     "newValues": [
                       "Programmes and activities"
                     ]
                    },
                   {
                     "transactionType": "LOCATION_UPDATE_NON_RESI",
                     "attribute": "Usage",
                     "oldValues": [
                       "Visit"
                     ],
                     "newValues": [
                       "Programmes/activities"
                     ]
                   },
                   {
                     "transactionType": "LOCATION_UPDATE_NON_RESI",
                     "attribute": "Non residential capacity",
                     "newValues": [
                       "99"
                     ]
                   }
                 ]
               }
            """.trimIndent(),
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can remove details of a locations of used by service`() {
        webTestClient.patch().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(removeService))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
             {
              "prisonId": "MDI",
              "code": "VISIT",
              "pathHierarchy": "Z-VISIT",
              "locationType": "VISITS",
              "active": true,
              "key": "MDI-Z-VISIT",
              "servicesUsingLocation": [],
              "internalMovementAllowed": false
            }
          """,
            JsonCompareMode.LENIENT,
          )

        webTestClient.get().uri("/locations/key/MDI-Z-VISIT?includeHistory=true")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
             {
              "prisonId": "MDI",
              "code": "VISIT",
              "pathHierarchy": "Z-VISIT",
              "locationType": "VISITS",
              "active": true,
              "key": "MDI-Z-VISIT",
              "usage": [
                  {
                    "usageType": "PROPERTY",
                    "capacity": 10,
                    "sequence": 99
                  },
                  {
                    "usageType": "OTHER",
                    "capacity": 10,
                    "sequence": 99
                  }
              ],
              "servicesUsingLocation": [],
              "internalMovementAllowed": false,
              "changeHistory": [
                {
                  "transactionType": "LOCATION_UPDATE_NON_RESI",
                  "attribute": "Use by service",
                  "oldValues": ["Official visits"]
                },
                 {
                  "transactionType": "LOCATION_UPDATE_NON_RESI",
                  "attribute": "Usage",
                  "oldValues": ["Visit"]
                }
              ]
            }
          """,
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can set internal movement using service type`() {
        webTestClient.patch().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(addInternalMovement))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
             {
              "prisonId": "MDI",
              "code": "VISIT",
              "pathHierarchy": "Z-VISIT",
              "locationType": "VISITS",
              "active": true,
              "key": "MDI-Z-VISIT",
              "servicesUsingLocation": [
                {
                  "serviceType": "INTERNAL_MOVEMENTS",
                  "serviceFamilyType": "INTERNAL_MOVEMENTS"
                }
              ],
              "internalMovementAllowed": true
            }
          """,
            JsonCompareMode.LENIENT,
          )

        webTestClient.get().uri("/locations/key/MDI-Z-VISIT?includeHistory=true")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
             {
              "prisonId": "MDI",
              "code": "VISIT",
              "pathHierarchy": "Z-VISIT",
              "locationType": "VISITS",
              "active": true,
              "key": "MDI-Z-VISIT",
              "usage": [
                {
                  "usageType": "MOVEMENT",
                  "capacity": 99,
                  "sequence": 99
                },
                {
                  "usageType": "PROPERTY",
                  "capacity": 10,
                  "sequence": 99
                },
                {
                  "usageType": "OTHER",
                  "capacity": 10,
                  "sequence": 99
                }
              ],
              "servicesUsingLocation": [
                {
                  "serviceType": "INTERNAL_MOVEMENTS",
                  "serviceFamilyType": "INTERNAL_MOVEMENTS"
                }
              ],
              "internalMovementAllowed":true,
              "changeHistory": [
                {
                  "transactionType": "LOCATION_UPDATE_NON_RESI",
                  "attribute": "Use by service",
                  "oldValues": [
                    "Official visits"
                  ],
                  "newValues": [
                    "Internal movements"
                  ]
                },
                {
                  "transactionType": "LOCATION_UPDATE_NON_RESI",
                  "attribute": "Usage",
                  "oldValues": [
                    "Visit"
                  ],
                  "newValues": [
                    "Movement"
                  ]
                },
                {
                  "transactionType": "LOCATION_UPDATE_NON_RESI",
                  "attribute": "Non residential capacity",
                  "newValues": [
                    "99"
                  ]
                },
                {
                  "transactionType": "LOCATION_UPDATE_NON_RESI",
                  "attribute": "Internal movement allowed",
                  "oldValues": [
                    "false"
                  ],
                  "newValues": [
                    "true"
                  ]
                }
              ]
            }
          """,
            JsonCompareMode.LENIENT,
          )
      }
    }
  }

  @DisplayName("PATCH /locations/non-residential/key/{key}")
  @Nested
  inner class PatchLocationTestByKey {
    val changeCode = PatchResidentialLocationRequest(
      code = "3",
    )

    val changeUsage = PatchNonResidentialLocationRequest(
      code = "MEDICAL",
      locationType = NonResidentialLocationType.APPOINTMENTS,
      servicesUsingLocation = setOf(ServiceType.APPOINTMENT),
    )

    val removeUsage = PatchNonResidentialLocationRequest(
      servicesUsingLocation = emptySet(),
    )

    @Nested
    inner class Security {
      @Test
      fun `access forbidden when no authority`() {
        webTestClient.patch().uri("/locations/non-residential/key/${landingZ1.getKey()}")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.patch().uri("/locations/non-residential/key/${landingZ1.getKey()}")
          .headers(setAuthorisation(roles = listOf()))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(changeCode))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.patch().uri("/locations/non-residential/key/${landingZ1.getKey()}")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(changeCode))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with right role, wrong scope`() {
        webTestClient.patch().uri("/locations/non-residential/key/${landingZ1.getKey()}")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS"), scopes = listOf("read")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(changeCode))
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class Validation {
      @Test
      fun `access client error bad data`() {
        webTestClient.patch().uri("/locations/non-residential/key/${landingZ1.getKey()}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue("""{"code": ""}""")
          .exchange()
          .expectStatus().is4xxClientError
      }

      @Test
      fun `cannot update to existing location`() {
        webTestClient.patch().uri("/locations/non-residential/key/${adjRoom.getKey()}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(changeCode.copy(code = "VISIT", parentId = wingZ.id))
          .exchange()
          .expectStatus().is4xxClientError
      }
    }

    @Nested
    inner class HappyPath {

      @Test
      fun `can update details of a locations non-res usage`() {
        webTestClient.patch().uri("/locations/non-residential/key/${visitRoom.getKey()}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(changeUsage))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
             {
              "prisonId": "MDI",
              "code": "MEDICAL",
              "pathHierarchy": "Z-MEDICAL",
              "locationType": "APPOINTMENTS",
              "active": true,
              "key": "MDI-Z-MEDICAL",
              "servicesUsingLocation": [
              {
                "serviceType": "APPOINTMENT",
                "serviceFamilyType": "ACTIVITIES_APPOINTMENTS"
                }
              ],
              "usage": [
                {
                  "usageType": "APPOINTMENT",
                  "capacity": 99,
                  "sequence": 99
                },
                {
                  "usageType": "PROPERTY",
                  "capacity": 10,
                  "sequence": 99
                },
                {
                  "usageType": "OTHER",
                  "capacity": 10,
                  "sequence": 99
                }
              ]
            }
          """,
            JsonCompareMode.LENIENT,
          )

        webTestClient.get().uri("/locations/${visitRoom.id}?includeHistory=true")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            """
               {
                 "key": "MDI-Z-MEDICAL",
                 "servicesUsingLocation": [
                   {
                      "serviceType": "APPOINTMENT",
                      "serviceFamilyType": "ACTIVITIES_APPOINTMENTS"
                   }
                 ],
                 "usage": [
                   {
                     "usageType": "APPOINTMENT",
                     "capacity": 99,
                     "sequence": 99
                   },
                   {
                      "usageType": "PROPERTY",
                      "capacity": 10,
                      "sequence": 99
                    },
                    {
                      "usageType": "OTHER",
                      "capacity": 10,
                      "sequence": 99
                    }
                 ],
                 "changeHistory": [
                   {
                     "attribute": "Location",
                     "oldValues": ["Z-VISIT"],
                     "newValues": ["Z-MEDICAL"]
                   },
                   {
                     "attribute": "Location type",
                     "oldValues": ["Visits"],
                     "newValues": ["Appointments"]
                   },
                   {
                      "attribute": "Use by service",
                      "oldValues": ["Official visits"],
                      "newValues": ["Appointments"]
                    },
                    {
                      "attribute": "Usage",
                      "oldValues": ["Visit"],
                      "newValues": ["Appointment"]
                    },
                    {
                      "attribute": "Non residential capacity",
                      "newValues": ["99"]
                    }
                  ]
               }
            """.trimIndent(),
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can remove details of a locations non-res usage`() {
        webTestClient.patch().uri("/locations/non-residential/key/${visitRoom.getKey()}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(jsonString(removeUsage))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
             {
              "prisonId": "MDI",
              "code": "VISIT",
              "pathHierarchy": "Z-VISIT",
              "locationType": "VISITS",
              "active": true,
              "key": "MDI-Z-VISIT",
              "usage": [
               {
                  "usageType": "PROPERTY",
                  "capacity": 10,
                  "sequence": 99
                },
                {
                  "usageType": "OTHER",
                  "capacity": 10,
                  "sequence": 99
                }
              ],
              "servicesUsingLocation": []
            }
          """,
            JsonCompareMode.LENIENT,
          )

        webTestClient.get().uri("/locations/key/MDI-Z-VISIT?includeHistory=true")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
             {
              "prisonId": "MDI",
              "code": "VISIT",
              "pathHierarchy": "Z-VISIT",
              "locationType": "VISITS",
              "active": true,
              "key": "MDI-Z-VISIT",
              "usage": [
                {
                  "usageType": "PROPERTY",
                  "capacity": 10,
                  "sequence": 99
                },
                {
                  "usageType": "OTHER",
                  "capacity": 10,
                  "sequence": 99
                }
              ],
              "changeHistory": [
                {
                  "attribute": "Use by service",
                  "oldValues": ["Official visits"]
                },
                {
                  "attribute": "Usage",
                  "oldValues": ["Visit"]
                }
              ]
            }
          """,
            JsonCompareMode.LENIENT,
          )
      }
    }
  }

  @DisplayName("GET /locations/prison/{prisonId}/non-residential")
  @Nested
  inner class GetNonResidentialLocationsTest {
    @Nested
    inner class Security {
      @Test
      fun `access forbidden when no authority`() {
        webTestClient.get().uri("/locations/prison/${wingZ.prisonId}/non-residential")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.get().uri("/locations/prison/${wingZ.prisonId}/non-residential")
          .headers(setAuthorisation(roles = listOf()))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.get().uri("/locations/prison/${wingZ.prisonId}/non-residential")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class Validation {
      @Test
      fun `access client error bad data`() {
        webTestClient.get().uri("/locations/prison/XXXYXT/non-residential")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().is4xxClientError
      }
    }

    @Nested
    inner class HappyPath {
      @Test
      fun `can retrieve all non-residential locations`() {
        webTestClient.get().uri("/locations/prison/${wingZ.prisonId}/non-residential")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
                [
                  {
                    "key": "MDI-Z-ADJUDICATION",
                    "pathHierarchy": "Z-ADJUDICATION",
                    "locationType": "ADJUDICATION_ROOM",
                    "usage": [
                      {
                        "usageType": "ADJUDICATION_HEARING",
                        "capacity": 15,
                        "sequence": 1
                      }
                    ],
                    "servicesUsingLocation": [
                      {
                        "serviceType": "HEARING_LOCATION",
                        "serviceFamilyType": "ADJUDICATIONS"
                      }
                    ]
                  },
                  {
                    "key": "MDI-Z-VISIT",
                    "pathHierarchy": "Z-VISIT",
                    "locationType": "VISITS",
                    "usage": [
                      {
                        "usageType": "VISIT",
                        "capacity": 15,
                        "sequence": 1
                      },
                      {
                        "usageType": "PROPERTY",
                        "capacity": 10,
                        "sequence": 99
                      },
                      {
                        "usageType": "OTHER",
                        "capacity": 10,
                        "sequence": 99
                      }
                    ],
                    "servicesUsingLocation": [
                      {
                        "serviceType": "OFFICIAL_VISITS",
                        "serviceFamilyType": "OFFICIAL_VISITS"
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

  @DisplayName("GET /locations/non-residential/summary/{prisonId}")
  @Nested
  inner class GetPagedNonResidentialLocationsTest {
    @Nested
    inner class Security {
      @Test
      fun `access forbidden when no authority`() {
        webTestClient.get().uri("/locations/non-residential/summary/${wingZ.prisonId}")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.get().uri("/locations/non-residential/summary/${wingZ.prisonId}")
          .headers(setAuthorisation(roles = listOf()))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.get().uri("/locations/non-residential/summary/${wingZ.prisonId}")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class Validation {
      @Test
      fun `access client error bad data`() {
        webTestClient.get().uri("/locations/non-residential/summary/XXXXXT")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().is4xxClientError
      }
    }

    @Nested
    inner class HappyPath {
      @Test
      fun `can retrieve all non-residential locations`() {
        webTestClient.get().uri("/locations/non-residential/summary/${wingZ.prisonId}")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
              {
                "prisonId": "${wingZ.prisonId}",
                "locations": {
                  "content": [
                    {
                      "localName": "Adjudication Room",
                      "code": "ADJUDICATION",
                      "pathHierarchy": "Z-ADJUDICATION",
                      "locationType": "ADJUDICATION_ROOM",
                      "permanentlyInactive": false,
                      "usedByGroupedServices": [
                        "ADJUDICATIONS"
                      ],
                      "usedByServices": [
                        "HEARING_LOCATION"
                      ],
                      "status": "ACTIVE",
                      "level": 2,
                      "locationHierarchy": [
                        { "code": "Z", "pathHierarchy": "Z", "level": 1, "type": "WING" },
                        { "localName": "Adjudication Room", "code": "ADJUDICATION", "pathHierarchy": "Z-ADJUDICATION", "level": 2, "type": "ADJUDICATION_ROOM" }
                      ]
                    },
                    {
                      "localName": "Visit Room",
                      "code": "VISIT",
                      "pathHierarchy": "Z-VISIT",
                      "locationType": "VISITS",
                      "permanentlyInactive": false,
                      "usedByGroupedServices": [
                        "OFFICIAL_VISITS"
                      ],
                      "usedByServices": [
                        "OFFICIAL_VISITS"
                      ],
                      "status": "ACTIVE",
                      "level": 2,
                      "locationHierarchy": [
                        { "code": "Z", "pathHierarchy": "Z", "level": 1, "type": "WING" },
                        { "localName": "Visit Room", "code": "VISIT", "pathHierarchy": "Z-VISIT", "level": 2, "type": "VISITS" }
                      ]
                    }
                  ]
                }
              }
                 """,
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can retrieve all active non-residential locations`() {
        webTestClient.get().uri("/locations/non-residential/summary/${wingZ.prisonId}?status=ACTIVE")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
              {
                "prisonId": "${wingZ.prisonId}",
                "locations": {
                  "content": [
                    {
                      "localName": "Adjudication Room",
                      "code": "ADJUDICATION",
                      "pathHierarchy": "Z-ADJUDICATION",
                      "locationType": "ADJUDICATION_ROOM",
                      "permanentlyInactive": false,
                      "usedByGroupedServices": [
                        "ADJUDICATIONS"
                      ],
                      "usedByServices": [
                        "HEARING_LOCATION"
                      ],
                      "status": "ACTIVE",
                      "level": 2,
                      "locationHierarchy": [
                        { "code": "Z", "pathHierarchy": "Z", "level": 1, "type": "WING" },
                        { "localName": "Adjudication Room", "code": "ADJUDICATION", "pathHierarchy": "Z-ADJUDICATION", "level": 2, "type": "ADJUDICATION_ROOM" }
                      ]
                    },
                    {
                      "localName": "Visit Room",
                      "code": "VISIT",
                      "pathHierarchy": "Z-VISIT",
                      "locationType": "VISITS",
                      "permanentlyInactive": false,
                      "usedByGroupedServices": [
                        "OFFICIAL_VISITS"
                      ],
                      "usedByServices": [
                        "OFFICIAL_VISITS"
                      ],
                      "status": "ACTIVE",
                      "level": 2,
                      "locationHierarchy": [
                        { "code": "Z", "pathHierarchy": "Z", "level": 1, "type": "WING" },
                        { "localName": "Visit Room", "code": "VISIT", "pathHierarchy": "Z-VISIT", "level": 2, "type": "VISITS" }
                      ]
                    }
                  ]
                }
              }
                 """,
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can retrieve non-residential locations matching wildcard names`() {
        webTestClient.get().uri("/locations/non-residential/summary/${wingZ.prisonId}?localName=CAT")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
              {
                "prisonId": "${wingZ.prisonId}",
                "locations": {
                  "content": [
                    {
                      "localName": "Adjudication Room",
                      "code": "ADJUDICATION",
                      "pathHierarchy": "Z-ADJUDICATION",
                      "locationType": "ADJUDICATION_ROOM",
                      "permanentlyInactive": false,
                      "usedByGroupedServices": [
                        "ADJUDICATIONS"
                      ],
                      "usedByServices": [
                        "HEARING_LOCATION"
                      ],
                      "status": "ACTIVE",
                      "level": 2
                    }
                  ]
                }
              }
                 """,
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can retrieve all inactive non-residential locations`() {
        webTestClient.get().uri("/locations/non-residential/summary/${wingZ.prisonId}?status=INACTIVE")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
              {
                "prisonId": "${wingZ.prisonId}",
                "locations": {
                  "content": [
                  ]
                }
              }
                 """,
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can retrieve all non-residential locations of a type`() {
        webTestClient.get().uri("/locations/non-residential/summary/${wingZ.prisonId}?locationType=ADJUDICATION_ROOM")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
              {
                "prisonId": "${wingZ.prisonId}",
                "locations": {
                 "content": [
                    {
                      "localName": "Adjudication Room",
                      "code": "ADJUDICATION",
                      "pathHierarchy": "Z-ADJUDICATION",
                      "locationType": "ADJUDICATION_ROOM",
                      "permanentlyInactive": false,
                      "usedByGroupedServices": [
                        "ADJUDICATIONS"
                      ],
                      "usedByServices": [
                        "HEARING_LOCATION"
                      ],
                      "status": "ACTIVE",
                      "level": 2
                    }
                  ]
                }
              }
                 """,
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can retrieve all non-residential locations of a service type`() {
        webTestClient.get().uri("/locations/non-residential/summary/${wingZ.prisonId}?serviceFamilyType=OFFICIAL_VISITS")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
              {
                "prisonId": "${wingZ.prisonId}",
                "locations": {
                "content": [
                    {
                      "localName": "Visit Room",
                      "code": "VISIT",
                      "pathHierarchy": "Z-VISIT",
                      "locationType": "VISITS",
                      "permanentlyInactive": false,
                      "usedByGroupedServices": [
                        "OFFICIAL_VISITS"
                      ],
                      "usedByServices": [
                        "OFFICIAL_VISITS"
                      ],
                      "status": "ACTIVE",
                      "level": 2
                    }
                  ]
                }
              }
                 """,
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can retrieve non-residential locations for multiple service families`() {
        webTestClient.get()
          .uri("/locations/non-residential/summary/${wingZ.prisonId}?serviceFamilyType=OFFICIAL_VISITS,ADJUDICATIONS")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody()
          .jsonPath("$.locations.content[?(@.localName == 'Visit Room')]").exists()
          .jsonPath("$.locations.content[?(@.localName == 'Adjudication Room')]").exists()
      }

      @Test
      fun `can retrieve a particular page of locations`() {
        webTestClient.get().uri("/locations/non-residential/summary/${wingZ.prisonId}?size=1&page=1")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
              {
                "prisonId": "${wingZ.prisonId}",
                "locations": {
                "content": [
                    {
                      "localName": "Visit Room",
                      "code": "VISIT",
                      "pathHierarchy": "Z-VISIT",
                      "locationType": "VISITS",
                      "permanentlyInactive": false,
                      "usedByGroupedServices": [
                        "OFFICIAL_VISITS"
                      ],
                      "usedByServices": [
                        "OFFICIAL_VISITS"
                      ],
                      "status": "ACTIVE",
                      "level": 2
                    }
                  ]
                }
              }
                 """,
            JsonCompareMode.LENIENT,
          )
      }
    }
  }

  @DisplayName("GET /locations/non-residential/prison/{prisonId}/service/{serviceType}")
  @Nested
  inner class ViewNonResidentialLocationsByServicesTest {

    @Nested
    inner class Security {

      @Test
      fun `access forbidden when no authority`() {
        webTestClient.get().uri("/locations/non-residential/prison/${wingZ.prisonId}/service/OFFICIAL_VISITS")
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.get().uri("/locations/non-residential/prison/${wingZ.prisonId}/service/OFFICIAL_VISITS")
          .headers(setAuthorisation(roles = listOf()))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.get().uri("/locations/non-residential/prison/${wingZ.prisonId}/service/OFFICIAL_VISITS")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class HappyPath {
      @Test
      fun `can retrieve locations from service type`() {
        webTestClient.get().uri("/locations/non-residential/prison/${wingZ.prisonId}/service/OFFICIAL_VISITS")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
                [{
                  "prisonId": "MDI",
                  "code": "VISIT",
                  "pathHierarchy": "Z-VISIT",
                  "locationType": "VISITS",
                  "servicesUsingLocation": [
                    {
                      "serviceType": "OFFICIAL_VISITS",
                      "serviceFamilyType": "OFFICIAL_VISITS"
                    }
                  ],
                  "key": "MDI-Z-VISIT"
                }]
                         """,
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `can retrieve locations by the cross-cutting VIDEO_ENABLED service type`() {
        // tag the visit room as video enabled, in addition to its existing official visits service
        webTestClient.patch().uri("/locations/non-residential/${visitRoom.id}")
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
          .header("Content-Type", "application/json")
          .bodyValue(
            jsonString(
              PatchNonResidentialLocationRequest(
                servicesUsingLocation = setOf(ServiceType.OFFICIAL_VISITS, ServiceType.VIDEO_ENABLED),
              ),
            ),
          )
          .exchange()
          .expectStatus().isOk

        webTestClient.get().uri("/locations/non-residential/prison/${wingZ.prisonId}/service/VIDEO_ENABLED")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
                [{
                  "prisonId": "MDI",
                  "code": "VISIT",
                  "pathHierarchy": "Z-VISIT",
                  "servicesUsingLocation": [
                    {
                      "serviceType": "VIDEO_ENABLED",
                      "serviceFamilyType": "VIDEO_LINK_APPOINTMENTS"
                    }
                  ],
                  "key": "MDI-Z-VISIT"
                }]
                         """,
            JsonCompareMode.LENIENT,
          )
      }
    }

    @Nested
    inner class Validation {
      @Test
      fun `should return client error for invalid usage type`() {
        webTestClient.get().uri("/locations/non-residential/prison/${wingZ.prisonId}/service/UNKNOWN")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().is4xxClientError
      }
    }
  }

  @DisplayName("POST /locations/non-residential/batch")
  @Nested
  inner class GetNonResidentialLocationsByIdsTest {

    @Nested
    inner class Security {
      @Test
      fun `access forbidden when no authority`() {
        webTestClient.post().uri("/locations/non-residential/batch")
          .header("Content-Type", "application/json")
          .bodyValue(listOf(visitRoom.id))
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.post().uri("/locations/non-residential/batch")
          .headers(setAuthorisation(roles = listOf()))
          .header("Content-Type", "application/json")
          .bodyValue(listOf(visitRoom.id))
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.post().uri("/locations/non-residential/batch")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .header("Content-Type", "application/json")
          .bodyValue(listOf(visitRoom.id))
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class HappyPath {
      @Test
      fun `returns the requested non-residential locations`() {
        webTestClient.post().uri("/locations/non-residential/batch")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .bodyValue(listOf(visitRoom.id, adjRoom.id))
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
              [
                {
                  "id": "${adjRoom.id}",
                  "prisonId": "MDI",
                  "code": "ADJUDICATION",
                  "pathHierarchy": "Z-ADJUDICATION",
                  "locationType": "ADJUDICATION_ROOM",
                  "status": "ACTIVE"
                },
                {
                  "id": "${visitRoom.id}",
                  "prisonId": "MDI",
                  "code": "VISIT",
                  "pathHierarchy": "Z-VISIT",
                  "locationType": "VISITS",
                  "status": "ACTIVE"
                }
              ]
            """,
            JsonCompareMode.LENIENT,
          )
      }

      @Test
      fun `only returns ids that are non-residential locations, ignoring residential and unknown ids`() {
        webTestClient.post().uri("/locations/non-residential/batch")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .bodyValue(listOf(visitRoom.id, cell1.id, UUID.randomUUID()))
          .exchange()
          .expectStatus().isOk
          .expectBody()
          .jsonPath("$.length()").isEqualTo(1)
          .jsonPath("$[0].id").isEqualTo(visitRoom.id.toString())
      }

      @Test
      fun `returns an empty list when no ids match a non-residential location`() {
        webTestClient.post().uri("/locations/non-residential/batch")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .bodyValue(listOf(cell1.id, UUID.randomUUID()))
          .exchange()
          .expectStatus().isOk
          .expectBody()
          .jsonPath("$.length()").isEqualTo(0)
      }
    }
  }

  @DisplayName("GET /locations/non-residential/prison/{prisonId}/local-name/{localName}")
  @Nested
  inner class ViewNonResidentialLocationsByLocalNameTest {

    @Nested
    inner class Security {

      @Test
      fun `access forbidden when no authority`() {
        webTestClient.get().uri("/locations/non-residential/prison/${wingZ.prisonId}/local-name/Visit Room")
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden when no role`() {
        webTestClient.get().uri("/locations/non-residential/prison/${wingZ.prisonId}/local-name/Visit Room")
          .headers(setAuthorisation(roles = listOf()))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.get().uri("/locations/non-residential/prison/${wingZ.prisonId}/local-name/Visit Room")
          .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class Validation {
      @Test
      fun `should return not found error for unknown local name`() {
        webTestClient.get().uri("/locations/non-residential/prison/${wingZ.prisonId}/local-name/UNKNOWN")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isNotFound
      }
    }

    @Nested
    inner class HappyPath {
      @Test
      fun `can retrieve a location by local name`() {
        webTestClient.get().uri("/locations/non-residential/prison/${wingZ.prisonId}/local-name/Visit Room")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .exchange()
          .expectStatus().isOk
          .expectBody().json(
            // language=json
            """
              [
                {
                  "prisonId": "MDI",
                  "localName":"Visit Room",
                  "code": "VISIT",
                  "pathHierarchy": "Z-VISIT",
                  "locationType": "VISITS",
                  "key": "MDI-Z-VISIT"
                }
              ]
               """,
            JsonCompareMode.LENIENT,
          )
      }
    }
  }

  @DisplayName("POST /locations/non-residential/prison/{prisonId}/align-children-to-parent-name")
  @Nested
  inner class AlignChildrenToParentNameTest {

    private val url = "/locations/non-residential/prison/MDI/align-children-to-parent-name"

    lateinit var sportsHall: NonResidentialLocation
    lateinit var usedByAppointments: NonResidentialLocation
    lateinit var noServices: NonResidentialLocation
    lateinit var usedByOtherService: NonResidentialLocation
    lateinit var chapel: NonResidentialLocation

    @BeforeEach
    fun setUp() {
      usedByAppointments = buildNonResidentialLocation(prisonId = "MDI", localName = "Sports Hall", pathHierarchy = "SHD1", serviceTypes = setOf(ServiceType.APPOINTMENT))
      noServices = buildNonResidentialLocation(prisonId = "MDI", localName = "sports hall", pathHierarchy = "SHD2")
      usedByOtherService = buildNonResidentialLocation(prisonId = "MDI", localName = "Sports Hall", pathHierarchy = "SHD3", serviceTypes = setOf(ServiceType.USE_OF_FORCE))
      sportsHall = repository.save(
        buildNonResidentialLocation(
          prisonId = "MDI",
          localName = "Sports Hall",
          serviceTypes = setOf(ServiceType.APPOINTMENT, ServiceType.PROGRAMMES_AND_ACTIVITIES),
        ).also {
          it.addChildLocation(usedByAppointments)
          it.addChildLocation(noServices)
          it.addChildLocation(usedByOtherService)
        },
      )

      chapel = repository.save(
        buildNonResidentialLocation(
          prisonId = "MDI",
          localName = "Chapel",
          serviceTypes = setOf(ServiceType.APPOINTMENT),
        ).also {
          it.addChildLocation(buildNonResidentialLocation(prisonId = "MDI", localName = "Chapel Vestry", serviceTypes = setOf(ServiceType.APPOINTMENT)))
        },
      )
    }

    private val bothParents get() = """"parentLocationIds": ["${sportsHall.id}", "${chapel.id}"]"""

    private fun align(body: String) = webTestClient.post().uri(url)
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
      .header("Content-Type", "application/json")
      .bodyValue(body)
      .exchange()
      .expectStatus().isOk
      .expectBody(AlignChildrenToParentNameReport::class.java)
      .returnResult().responseBody!!

    private fun location(id: UUID) = webTestClient.get().uri("/locations/$id")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody(Location::class.java)
      .returnResult().responseBody!!

    @Nested
    inner class Security {

      @Test
      fun `access forbidden when no authority`() {
        webTestClient.post().uri(url)
          .header("Content-Type", "application/json")
          .bodyValue("{}")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.post().uri(url)
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .bodyValue("{}")
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class HappyPath {

      @Test
      fun `a dry run of step 1 is the default, reports what would be done, including what step 2 could archive, and changes nothing`() {
        val locationsBefore = repository.count()

        val report = align("""{ $bothParents }""")

        assertThat(report.step).isEqualTo(AlignmentStep.ALIGN)
        assertThat(report.dryRun).isTrue()
        val byParent = report.parents.associateBy { it.parentId }
        assertThat(byParent[chapel.id]!!.action).isEqualTo(AlignmentAction.CREATE_CHILD)
        val sportsHallResult = byParent[sportsHall.id]!!
        assertThat(sportsHallResult.action).isEqualTo(AlignmentAction.ADD_SERVICES_TO_CHILD)
        assertThat(sportsHallResult.keptChild!!.id).isEqualTo(usedByAppointments.id)
        assertThat(sportsHallResult.servicesAddedToChild).containsExactly(ServiceType.PROGRAMMES_AND_ACTIVITIES)
        assertThat(sportsHallResult.duplicateChildren.map { it.id to it.canBeArchived })
          .containsExactlyInAnyOrder(noServices.id!! to true, usedByOtherService.id!! to false)
        assertThat(report.duplicatesThatCanBeArchived).isEqualTo(1)
        assertThat(report.duplicatesThatCannotBeArchived).isEqualTo(1)

        assertThat(repository.count()).isEqualTo(locationsBefore)
        assertThat(location(usedByAppointments.id!!).servicesUsingLocation?.map { it.serviceType }).containsExactly(ServiceType.APPOINTMENT)
        assertThat(getNumberOfMessagesCurrentlyOnQueue()).isZero()
      }

      @Test
      fun `step 1 creates the missing child and gives the kept child the parent's services, without archiving or renaming`() {
        val report = align("""{ "step": "ALIGN", "dryRun": false, $bothParents }""")

        val createdChildId = report.parents.single { it.parentId == chapel.id }.createdChild!!.id!!
        val createdChild = location(createdChildId)
        assertThat(createdChild.localName).isEqualTo("Chapel")
        assertThat(createdChild.parentId).isEqualTo(chapel.id)

        assertThat(location(usedByAppointments.id!!).servicesUsingLocation?.map { it.serviceType })
          .containsExactlyInAnyOrder(ServiceType.APPOINTMENT, ServiceType.PROGRAMMES_AND_ACTIVITIES)
        listOf(noServices, usedByOtherService).forEach { duplicate ->
          val unchanged = location(duplicate.id!!)
          assertThat(unchanged.status).isEqualTo(DerivedLocationStatus.ACTIVE)
          assertThat(unchanged.localName).isEqualTo(duplicate.localName)
        }

        getDomainEvents(2).let { events ->
          assertThat(events.map { it.eventType to it.additionalInformation?.id }).containsExactlyInAnyOrder(
            "location.inside.prison.amended" to usedByAppointments.id,
            "location.inside.prison.created" to createdChildId,
          )
        }
      }

      @Test
      fun `step 2 skips a parent until step 1 has prepared the kept child`() {
        val report = align("""{ "step": "ARCHIVE_DUPLICATES", "dryRun": false, "parentLocationIds": ["${sportsHall.id}"] }""")

        assertThat(report.parents.single().action).isEqualTo(AlignmentAction.SKIPPED)
        assertThat(report.parents.single().reason).startsWith("Run step 1 first")
        assertThat(location(noServices.id!!).status).isEqualTo(DerivedLocationStatus.ACTIVE)
        assertThat(getNumberOfMessagesCurrentlyOnQueue()).isZero()
      }

      @Test
      fun `step 2 archives the duplicate it can and reports the one used by another service`() {
        align("""{ "step": "ALIGN", "dryRun": false, $bothParents }""")
        purgeDomainEvents()

        val report = align("""{ "step": "ARCHIVE_DUPLICATES", "dryRun": false, "parentLocationIds": ["${sportsHall.id}"] }""")

        val result = report.parents.single()
        assertThat(result.action).isEqualTo(AlignmentAction.ARCHIVE_SOME_DUPLICATES)
        assertThat(result.keptChild!!.id).isEqualTo(usedByAppointments.id)
        val blocked = result.duplicateChildren.single { it.id == usedByOtherService.id }
        assertThat(blocked.archived).isFalse()
        assertThat(blocked.reasonCannotArchive).isEqualTo("Used by other services the kept child is not used by: USE_OF_FORCE")
        assertThat(result.duplicateChildren.single { it.id == noServices.id }.archived).isTrue()

        assertThat(location(noServices.id!!).status).isEqualTo(DerivedLocationStatus.ARCHIVED)
        assertThat(location(usedByOtherService.id!!).status).isEqualTo(DerivedLocationStatus.ACTIVE)
        assertThat(location(usedByAppointments.id!!).status).isEqualTo(DerivedLocationStatus.ACTIVE)

        getDomainEvents(1).let { events ->
          assertThat(events.single().eventType).isEqualTo("location.inside.prison.amended")
          assertThat(events.single().additionalInformation?.id).isEqualTo(noServices.id)
        }
      }

      @Test
      fun `running both steps again changes nothing`() {
        align("""{ "step": "ALIGN", "dryRun": false, $bothParents }""")
        align("""{ "step": "ARCHIVE_DUPLICATES", "dryRun": false, $bothParents }""")
        purgeDomainEvents()

        val step1 = align("""{ "step": "ALIGN", "dryRun": false, $bothParents }""")
        val step2 = align("""{ "step": "ARCHIVE_DUPLICATES", "dryRun": false, $bothParents }""")

        assertThat(step1.parents.map { it.action }).containsOnly(AlignmentAction.NO_ACTION)
        assertThat(step2.parents.associate { it.parentId to it.action }).isEqualTo(
          mapOf(sportsHall.id to AlignmentAction.CANNOT_ARCHIVE_DUPLICATES, chapel.id to AlignmentAction.NO_ACTION),
        )
        assertThat(getNumberOfMessagesCurrentlyOnQueue()).isZero()
      }
    }
  }

  @DisplayName("POST /locations/non-residential/prison/{prisonId}/tidy-local-names")
  @Nested
  inner class TidyLocalNamesTest {

    private val url = "/locations/non-residential/prison/MDI/tidy-local-names"

    lateinit var leadingSpace: NonResidentialLocation
    lateinit var trailingSpace: NonResidentialLocation
    lateinit var bothEnds: NonResidentialLocation
    lateinit var sharedNames: List<NonResidentialLocation>
    lateinit var clashing: NonResidentialLocation
    lateinit var existingWorkshop: NonResidentialLocation
    lateinit var alreadyTidy: NonResidentialLocation

    private val tidiedLocations get() = listOf(leadingSpace, trailingSpace, bothEnds) + sharedNames
    private val allIds get() = (tidiedLocations + clashing + alreadyTidy).joinToString(", ") { "\"${it.id}\"" }

    @BeforeEach
    fun setUp() {
      leadingSpace = repository.save(buildNonResidentialLocation(prisonId = "MDI", localName = " Leading Room", pathHierarchy = "TLEAD"))
      trailingSpace = repository.save(buildNonResidentialLocation(prisonId = "MDI", localName = "Trailing Room ", pathHierarchy = "TTRAIL"))
      bothEnds = repository.save(buildNonResidentialLocation(prisonId = "MDI", localName = "  Both Ends\t", pathHierarchy = "TBOTH"))
      // Like the property boxes at Chelmsford: many locations that already share the same untidy name
      sharedNames = (1..3).map { repository.save(buildNonResidentialLocation(prisonId = "MDI", localName = "Supp Shelf ", pathHierarchy = "TSHELF$it")) }
      clashing = repository.save(buildNonResidentialLocation(prisonId = "MDI", localName = " Workshop 02B", pathHierarchy = "TWS02B"))
      existingWorkshop = repository.save(buildNonResidentialLocation(prisonId = "MDI", localName = "WORKSHOP 02B", pathHierarchy = "WS02B"))
      alreadyTidy = repository.save(buildNonResidentialLocation(prisonId = "MDI", localName = "Tidy Room", pathHierarchy = "TTIDY"))
    }

    private fun tidy(body: String) = webTestClient.post().uri(url)
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
      .header("Content-Type", "application/json")
      .bodyValue(body)
      .exchange()
      .expectStatus().isOk
      .expectBody(TidyLocalNamesReport::class.java)
      .returnResult().responseBody!!

    private fun storedName(location: NonResidentialLocation) = repository.findById(location.id!!).get().localName

    @Nested
    inner class Security {

      @Test
      fun `access forbidden when no authority`() {
        webTestClient.post().uri(url)
          .header("Content-Type", "application/json")
          .bodyValue("{}")
          .exchange()
          .expectStatus().isUnauthorized
      }

      @Test
      fun `access forbidden with wrong role`() {
        webTestClient.post().uri(url)
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .header("Content-Type", "application/json")
          .bodyValue("{}")
          .exchange()
          .expectStatus().isForbidden
      }

      @Test
      fun `access forbidden without write scope`() {
        webTestClient.post().uri(url)
          .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("read")))
          .header("Content-Type", "application/json")
          .bodyValue("{}")
          .exchange()
          .expectStatus().isForbidden
      }
    }

    @Nested
    inner class HappyPath {

      @Test
      fun `a dry run is the default, reports what would be done and changes nothing`() {
        val report = tidy("{}")

        assertThat(report.dryRun).isTrue()
        val byId = report.locations.associateBy { it.id }
        assertThat(byId[leadingSpace.id]!!.action).isEqualTo(TidyLocalNameAction.TIDIED)
        assertThat(byId[leadingSpace.id]!!.newName).isEqualTo("Leading Room")
        assertThat(byId[bothEnds.id]!!.newName).isEqualTo("Both Ends")
        assertThat(sharedNames.map { byId[it.id]!!.action }).containsOnly(TidyLocalNameAction.TIDIED)
        assertThat(byId[clashing.id]!!.action).isEqualTo(TidyLocalNameAction.SKIPPED)
        assertThat(byId).doesNotContainKeys(alreadyTidy.id, existingWorkshop.id)

        assertThat(storedName(leadingSpace)).isEqualTo(" Leading Room")
        assertThat(getNumberOfMessagesCurrentlyOnQueue()).isZero()
      }

      @Test
      fun `tidies names, records history and publishes an amended event for each location`() {
        val report = tidy("""{ "dryRun": false, "locationIds": [$allIds] }""")

        assertThat(report.dryRun).isFalse()
        assertThat(report.summary).isEqualTo(mapOf(TidyLocalNameAction.TIDIED to 6, TidyLocalNameAction.SKIPPED to 2))

        assertThat(storedName(leadingSpace)).isEqualTo("Leading Room")
        assertThat(storedName(trailingSpace)).isEqualTo("Trailing Room")
        assertThat(storedName(bothEnds)).isEqualTo("Both Ends")
        assertThat(sharedNames.map { storedName(it) }).containsOnly("Supp Shelf")
        assertThat(storedName(alreadyTidy)).isEqualTo("Tidy Room")

        getDomainEvents(6).let { events ->
          assertThat(events.map { it.eventType to it.additionalInformation?.id }).containsExactlyInAnyOrderElementsOf(
            tidiedLocations.map { "location.inside.prison.amended" to it.id },
          )
        }

        val history = webTestClient.get().uri("/locations/${leadingSpace.id}?includeHistory=true")
          .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
          .exchange()
          .expectStatus().isOk
          .expectBody(Location::class.java)
          .returnResult().responseBody!!
          .changeHistory!!
          .single { it.attribute == "Local name" }
        assertThat(history.oldValues).containsExactly(" Leading Room")
        assertThat(history.newValues).containsExactly("Leading Room")
      }

      @Test
      fun `skips a location whose tidied name another location already has`() {
        val report = tidy("""{ "dryRun": false, "locationIds": ["${clashing.id}"] }""")

        val result = report.locations.single()
        assertThat(result.action).isEqualTo(TidyLocalNameAction.SKIPPED)
        assertThat(result.reason).isEqualTo("Another location in the prison is already called 'Workshop 02B'")
        assertThat(storedName(clashing)).isEqualTo(" Workshop 02B")
        assertThat(storedName(existingWorkshop)).isEqualTo("WORKSHOP 02B")
        assertThat(getNumberOfMessagesCurrentlyOnQueue()).isZero()
      }

      @Test
      fun `skips locations with different spacing that would be tidied to the same name`() {
        val leading = repository.save(buildNonResidentialLocation(prisonId = "MDI", localName = " Store Room", pathHierarchy = "TSTORE1"))
        val trailing = repository.save(buildNonResidentialLocation(prisonId = "MDI", localName = "store room  ", pathHierarchy = "TSTORE2"))

        // Even when only one of them is requested, so batching cannot tidy one and leave the other
        val oneRequested = tidy("""{ "dryRun": false, "locationIds": ["${leading.id}"] }""")
        val bothRequested = tidy("""{ "dryRun": false, "locationIds": ["${leading.id}", "${trailing.id}"] }""")

        assertThat(oneRequested.locations.single().action).isEqualTo(TidyLocalNameAction.SKIPPED)
        assertThat(bothRequested.locations.map { it.action }).containsOnly(TidyLocalNameAction.SKIPPED)
        assertThat(bothRequested.locations.map { it.reason }).containsOnly(
          "Other locations with different spacing would also be tidied to 'Store Room'",
          "Other locations with different spacing would also be tidied to 'store room'",
        )
        assertThat(storedName(leading)).isEqualTo(" Store Room")
        assertThat(storedName(trailing)).isEqualTo("store room  ")
        assertThat(getNumberOfMessagesCurrentlyOnQueue()).isZero()
      }

      @Test
      fun `only the requested locations are tidied, and ones that need no tidying are reported as skipped`() {
        val report = tidy("""{ "dryRun": false, "locationIds": ["${trailingSpace.id}", "${alreadyTidy.id}"] }""")

        val byId = report.locations.associateBy { it.id }
        assertThat(byId.keys).containsExactlyInAnyOrder(trailingSpace.id, alreadyTidy.id)
        assertThat(byId[trailingSpace.id]!!.action).isEqualTo(TidyLocalNameAction.TIDIED)
        assertThat(byId[alreadyTidy.id]!!.action).isEqualTo(TidyLocalNameAction.SKIPPED)
        assertThat(storedName(leadingSpace)).isEqualTo(" Leading Room")
        getDomainEvents(1)
      }

      @Test
      fun `running again changes nothing`() {
        tidy("""{ "dryRun": false, "locationIds": [$allIds] }""")
        purgeDomainEvents()

        val report = tidy("""{ "dryRun": false, "locationIds": [$allIds] }""")

        assertThat(report.summary[TidyLocalNameAction.TIDIED]).isZero()
        assertThat(getNumberOfMessagesCurrentlyOnQueue()).isZero()
      }
    }
  }

  @DisplayName("Local names are tidied when saved")
  @Nested
  inner class TidyLocalNameOnSaveTest {

    lateinit var gym: NonResidentialLocation

    @BeforeEach
    fun setUp() {
      gym = repository.save(buildNonResidentialLocation(prisonId = "MDI", localName = "Main Gym", pathHierarchy = "TGYM", serviceTypes = setOf(ServiceType.APPOINTMENT)))
    }

    private fun createBasic(localName: String) = webTestClient.post().uri("/locations/non-residential/MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
      .header("Content-Type", "application/json")
      .bodyValue(jsonString(CreateOrUpdateNonResidentialLocationRequest(localName = localName, servicesUsingLocation = setOf(ServiceType.APPOINTMENT))))
      .exchange()

    private fun storedName(id: UUID) = repository.findById(id).get().localName

    private fun localNameHistoryCount(id: UUID) = webTestClient.get().uri("/locations/$id?includeHistory=true")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody(Location::class.java)
      .returnResult().responseBody!!
      .changeHistory.orEmpty().count { it.attribute == "Local name" }

    @Test
    fun `a new location's name is stored without surrounding or repeated spaces`() {
      val response = createBasic("  Art \t  Room\u00A0")
        .expectStatus().isCreated
        .expectBody(String::class.java)
        .returnResult().responseBody!!

      assertThat(storedName(UUID.fromString(JsonPath.read(response, "$.id")))).isEqualTo("Art Room")
    }

    @Test
    fun `a name made only of spaces is rejected, including a non-breaking space`() {
      createBasic("\u00A0").expectStatus().isBadRequest
    }

    @Test
    fun `a name that matches an existing one apart from spaces and case is a duplicate`() {
      createBasic(" main  gym ").expectStatus().isEqualTo(409)
    }

    @Test
    fun `an update stores the tidied name`() {
      webTestClient.put().uri("/locations/non-residential/${gym.id}")
        .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
        .header("Content-Type", "application/json")
        .bodyValue(jsonString(CreateOrUpdateNonResidentialLocationRequest(localName = " Sports  Hall ", servicesUsingLocation = setOf(ServiceType.APPOINTMENT))))
        .exchange()
        .expectStatus().isOk

      assertThat(storedName(gym.id!!)).isEqualTo("Sports Hall")
    }

    @Test
    fun `a patch that only adds spaces changes nothing`() {
      webTestClient.patch().uri("/locations/non-residential/${gym.id}")
        .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
        .header("Content-Type", "application/json")
        .bodyValue(jsonString(PatchNonResidentialLocationRequest(localName = "  Main Gym ")))
        .exchange()
        .expectStatus().isOk

      assertThat(storedName(gym.id!!)).isEqualTo("Main Gym")
      assertThat(localNameHistoryCount(gym.id!!)).isZero()
    }

    @Test
    fun `a look-up by name ignores surrounding spaces`() {
      webTestClient.get().uri("/locations/non-residential/prison/MDI/local-name/ Main Gym ")
        .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
        .exchange()
        .expectStatus().isOk
        .expectBody().jsonPath("$[0].id").isEqualTo(gym.id.toString())
    }
  }
}
