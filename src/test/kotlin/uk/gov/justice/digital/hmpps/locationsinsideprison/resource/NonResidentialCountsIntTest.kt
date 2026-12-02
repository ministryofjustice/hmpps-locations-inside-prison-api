package uk.gov.justice.digital.hmpps.locationsinsideprison.resource

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.test.web.reactive.server.expectBody
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.CommonDataTestBase
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LocationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.NonResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.NonResidentialUsageType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ServiceType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.buildNonResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.NonResidentialCounts

/**
 * The counts endpoint replaces the one-call-per-filter-option counts the UI used to make (MAPB-1210), so
 * every number must be exactly the total the summary endpoint gives for that one filter option.
 */
class NonResidentialCountsIntTest : CommonDataTestBase() {

  private fun counts(prisonId: String = "SKI", filterParents: Boolean = false) = webTestClient.get()
    .uri("/locations/non-residential/summary/$prisonId/counts?filterParents=$filterParents")
    .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
    .exchange()
    .expectStatus().isOk
    .expectBody<NonResidentialCounts>()
    .returnResult().responseBody!!

  private fun summaryTotal(prisonId: String, query: String): Long = webTestClient.get()
    .uri("/locations/non-residential/summary/$prisonId?size=1&$query")
    .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
    .exchange()
    .expectStatus().isOk
    .expectBody(String::class.java)
    .returnResult().responseBody!!
    .let { objectMapper.readTree(it).at("/locations/totalElements").asLong() }

  private fun save(
    localName: String,
    pathHierarchy: String,
    status: LocationStatus = LocationStatus.ACTIVE,
    locationType: LocationType = LocationType.LOCATION,
    serviceTypes: Set<ServiceType> = emptySet(),
    usageTypes: Set<NonResidentialUsageType> = emptySet(),
    parent: NonResidentialLocation? = null,
  ): NonResidentialLocation {
    val location = repository.save(
      buildNonResidentialLocation(
        prisonId = "SKI",
        localName = localName,
        pathHierarchy = pathHierarchy,
        status = status,
        locationType = locationType,
        serviceTypes = serviceTypes,
        usageTypes = usageTypes,
      ),
    )
    if (parent == null) return location
    parent.addChildLocation(location)
    repository.save(parent)
    return location
  }

  /**
   * At SKI:
   *  - Room A, active, appointments and use of force
   *  - Room B, inactive, official visits
   *  - Room C, archived, appointments
   *  - Wing, an active parent with appointments and use of force, and its child Wing Room, active, use of force
   *  - Old Block, a parent hidden from the list, and its child Old Block Room, active, appointments
   *  - Planned Room, draft, appointments: counted under DRAFT but in no service count
   *  - left out: a property-only box, an unused shelf, and RTU
   */
  @BeforeEach
  fun createLocations() {
    save("Room A", "ROOMA", serviceTypes = setOf(ServiceType.APPOINTMENT, ServiceType.USE_OF_FORCE))
    save("Room B", "ROOMB", status = LocationStatus.INACTIVE, serviceTypes = setOf(ServiceType.OFFICIAL_VISITS))
    save("Room C", "ROOMC", status = LocationStatus.ARCHIVED, serviceTypes = setOf(ServiceType.APPOINTMENT))
    val wing = save("Wing", "WING", serviceTypes = setOf(ServiceType.APPOINTMENT, ServiceType.USE_OF_FORCE))
    save("Wing Room", "WING-ROOM", serviceTypes = setOf(ServiceType.USE_OF_FORCE), parent = wing)
    val oldBlock = save("Old Block", "OLDBLOCK")
    save("Old Block Room", "OLDBLOCK-ROOM", serviceTypes = setOf(ServiceType.APPOINTMENT), parent = oldBlock)
    save("Planned Room", "PLANNED", status = LocationStatus.DRAFT, serviceTypes = setOf(ServiceType.APPOINTMENT))
    save("Property Box", "PROPBOX", locationType = LocationType.BOX, usageTypes = setOf(NonResidentialUsageType.PROPERTY))
    save("Valuables", "VALUABLES", locationType = LocationType.SHELF)
    save("Reception", "RTU", serviceTypes = setOf(ServiceType.APPOINTMENT))

    webTestClient.put().uri("/locations/non-residential/${oldBlock.id}/hide")
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("read", "write")))
      .exchange()
      .expectStatus().isOk
  }

  @Nested
  inner class Security {
    @Test
    fun `requires authentication`() {
      webTestClient.get().uri("/locations/non-residential/summary/SKI/counts")
        .exchange()
        .expectStatus().isUnauthorized
    }

    @Test
    fun `requires the VIEW_LOCATIONS role`() {
      webTestClient.get().uri("/locations/non-residential/summary/SKI/counts")
        .headers(setAuthorisation(roles = listOf("ROLE_BANANAS")))
        .exchange()
        .expectStatus().isForbidden
    }

    @Test
    fun `rejects an invalid prison id`() {
      webTestClient.get().uri("/locations/non-residential/summary/SKIP/counts")
        .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
        .exchange()
        .expectStatus().isBadRequest
    }
  }

  @Nested
  inner class Counting {
    @Test
    fun `counts by status, with a hidden parent counted as archived`() {
      assertThat(counts().statuses).containsExactlyInAnyOrderEntriesOf(
        mapOf(
          LocationStatus.ACTIVE to 4L, // Room A, Wing, Wing Room, Old Block Room
          LocationStatus.INACTIVE to 1L, // Room B
          LocationStatus.ARCHIVED to 2L, // Room C, Old Block (hidden)
          LocationStatus.DRAFT to 1L, // Planned Room
        ),
      )
    }

    @Test
    fun `counts by service, counting a parent only for services shown on a parent`() {
      assertThat(counts().serviceTypes)
        .containsEntry(ServiceType.APPOINTMENT, 4L) // Room A, Room C, Wing, Old Block Room - not Planned Room, a draft
        .containsEntry(ServiceType.USE_OF_FORCE, 2L) // Room A, Wing Room - not the Wing, a parent
        .containsEntry(ServiceType.OFFICIAL_VISITS, 1L) // Room B
        .containsEntry(ServiceType.HEARING_LOCATION, 0L)
        .containsOnlyKeys(*ServiceType.entries.toTypedArray())
    }

    @Test
    fun `counts only leaf locations when filterParents is set`() {
      val counts = counts(filterParents = true)

      assertThat(counts.statuses)
        .containsEntry(LocationStatus.ACTIVE, 3L) // Room A, Wing Room, Old Block Room
        .containsEntry(LocationStatus.INACTIVE, 1L)
        .containsEntry(LocationStatus.ARCHIVED, 1L) // Room C
        .containsEntry(LocationStatus.DRAFT, 1L) // Planned Room
      assertThat(counts.serviceTypes)
        .containsEntry(ServiceType.APPOINTMENT, 3L) // Room A, Room C, Old Block Room
        .containsEntry(ServiceType.USE_OF_FORCE, 2L)
    }

    @Test
    fun `a prison with no non-residential locations has every count at zero`() {
      val counts = counts(prisonId = "WWI")

      assertThat(counts.prisonId).isEqualTo("WWI")
      assertThat(counts.statuses.values).containsOnly(0L)
      assertThat(counts.serviceTypes.values).containsOnly(0L)
    }
  }

  @Nested
  inner class AgreesWithTheSummary {
    @ParameterizedTest
    @CsvSource("SKI,false", "SKI,true", "MDI,false", "MDI,true")
    fun `every count matches the summary total for the same filter`(prisonId: String, filterParents: Boolean) {
      val counts = counts(prisonId = prisonId, filterParents = filterParents)

      LocationStatus.entries.forEach { status ->
        assertThat(counts.statuses[status])
          .describedAs("$prisonId $status (filterParents=$filterParents)")
          .isEqualTo(summaryTotal(prisonId, "status=$status&filterParents=$filterParents"))
      }
      ServiceType.entries.forEach { serviceType ->
        assertThat(counts.serviceTypes[serviceType])
          .describedAs("$prisonId $serviceType (filterParents=$filterParents)")
          .isEqualTo(summaryTotal(prisonId, "status=ACTIVE,INACTIVE,ARCHIVED&serviceType=$serviceType&filterParents=$filterParents"))
      }
    }
  }
}
