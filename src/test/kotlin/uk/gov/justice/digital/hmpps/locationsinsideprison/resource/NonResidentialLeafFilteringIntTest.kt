package uk.gov.justice.digital.hmpps.locationsinsideprison.resource

import org.junit.jupiter.api.Test
import org.springframework.test.json.JsonCompareMode
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.CommonDataTestBase
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LocationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.NonResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.NonResidentialUsageType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ServiceType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.buildNonResidentialLocation

class NonResidentialLeafFilteringIntTest : CommonDataTestBase() {

  @Test
  fun `can retrieve only leaf non-residential locations`() {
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
    repository.save(parentNonRes)

    // Only the child should be returned
    webTestClient.get().uri("/locations/non-residential/summary/MDI?filterParents=true")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Parent Location')]").doesNotExist()
      .jsonPath("$.locations.content[?(@.localName == 'Child Location')]").exists()
  }

  @Test
  fun `property-only locations are excluded unless includeProperty is set`() {
    // Solely used for property storage (its only usage is PROPERTY).
    repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PROPBOX",
        localName = "Property Box",
        locationType = LocationType.BOX,
        usageTypes = setOf(NonResidentialUsageType.PROPERTY),
      ),
    )

    // Property storage is excluded by default...
    webTestClient.get().uri("/locations/non-residential/summary/MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Property Box')]").doesNotExist()

    // ...but returned when includeProperty=true.
    webTestClient.get().uri("/locations/non-residential/summary/MDI?includeProperty=true")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Property Box')]").exists()
  }

  @Test
  fun `locations used for property and another service are always returned`() {
    // Used for property AND appointments - should not be filtered out.
    repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "MIXED",
        localName = "Mixed Use",
        locationType = LocationType.LOCATION,
        serviceTypes = setOf(ServiceType.APPOINTMENT),
        usageTypes = setOf(NonResidentialUsageType.PROPERTY),
      ),
    )

    webTestClient.get().uri("/locations/non-residential/summary/MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Mixed Use')]").exists()
  }

  @Test
  fun `box locations without a property usage are still returned`() {
    // A BOX with no PROPERTY usage is not property storage, so location type alone must not exclude it.
    repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PLAINBOX",
        localName = "Plain Box",
        locationType = LocationType.BOX,
        serviceTypes = setOf(ServiceType.APPOINTMENT),
      ),
    )

    webTestClient.get().uri("/locations/non-residential/summary/MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Plain Box')]").exists()
  }

  @Test
  fun `boxes and shelves with no usage or service are property storage and excluded unless includeProperty is set`() {
    // Property stores that have lost their PROPERTY usage - NOMIS drops usages on deactivation, and many
    // legacy property boxes never had one (MAPB-923). Active and inactive alike.
    repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PROP_BOXES-PB1",
        localName = "Property Box 1",
        locationType = LocationType.BOX,
      ),
    )
    repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PROP_BOXES-PB2",
        localName = "Property Box 2",
        locationType = LocationType.BOX,
        status = LocationStatus.INACTIVE,
      ),
    )
    repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PROP_BOXES-VAL1",
        localName = "Valuables 1",
        locationType = LocationType.SHELF,
      ),
    )

    webTestClient.get().uri("/locations/non-residential/summary/MDI?status=ACTIVE,INACTIVE,ARCHIVED")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Property Box 1')]").doesNotExist()
      .jsonPath("$.locations.content[?(@.localName == 'Property Box 2')]").doesNotExist()
      .jsonPath("$.locations.content[?(@.localName == 'Valuables 1')]").doesNotExist()

    webTestClient.get().uri("/locations/non-residential/summary/MDI?status=ACTIVE,INACTIVE,ARCHIVED&includeProperty=true")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Property Box 1')]").exists()
      .jsonPath("$.locations.content[?(@.localName == 'Property Box 2')]").exists()
      .jsonPath("$.locations.content[?(@.localName == 'Valuables 1')]").exists()
  }

  @Test
  fun `boxes and shelves with a usage or service of their own, and other locations with neither, are still returned`() {
    repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "SHELF1",
        localName = "Used Shelf",
        locationType = LocationType.SHELF,
        usageTypes = setOf(NonResidentialUsageType.OCCURRENCE),
      ),
    )
    // VIDEO_ENABLED has no matching usage type, so this box has a service but no usage.
    repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "VIDEOBOX",
        localName = "Video Box",
        locationType = LocationType.BOX,
        serviceTypes = setOf(ServiceType.VIDEO_ENABLED),
      ),
    )
    // Only boxes and shelves are taken to be property storage; any other type with no usage is left alone.
    repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "ROOM1",
        localName = "Unused Room",
        locationType = LocationType.ROOM,
      ),
    )

    webTestClient.get().uri("/locations/non-residential/summary/MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Used Shelf')]").exists()
      .jsonPath("$.locations.content[?(@.localName == 'Video Box')]").exists()
      .jsonPath("$.locations.content[?(@.localName == 'Unused Room')]").exists()
  }

  @Test
  fun `can retrieve all non-residential locations`() {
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
    repository.save(parentNonRes)

    webTestClient.get().uri("/locations/non-residential/summary/MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Parent Location')]").exists()
      .jsonPath("$.locations.content[?(@.localName == 'Child Location')]").exists()
  }

  @Test
  fun `parents filter service types that cannot be changed`() {
    val parentNonRes = repository.save(
      buildNonResidentialLocation(
        prisonId = "PVI",
        pathHierarchy = "PARENT",
        localName = "Parent Location",
        serviceTypes = setOf(ServiceType.APPOINTMENT, ServiceType.USE_OF_FORCE),
      ),
    )
    val childNonRes = repository.save(
      buildNonResidentialLocation(
        prisonId = "PVI",
        pathHierarchy = "PARENT-CHILD",
        localName = "Child Location",
        serviceTypes = setOf(ServiceType.APPOINTMENT, ServiceType.USE_OF_FORCE),
      ),
    )
    parentNonRes.addChildLocation(childNonRes)
    repository.save(parentNonRes)

    webTestClient.get().uri("/locations/non-residential/summary/PVI")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody().json(
        """
          {
            "prisonId": "PVI",
            "locations": {
              "content": [
                {
                  "localName": "Child Location",
                  "code": "CHILD",
                  "pathHierarchy": "PARENT-CHILD",
                  "isLeafLevel": true,
                  "usedByGroupedServices": [
                    "ACTIVITIES_APPOINTMENTS",
                    "USE_OF_FORCE"
                  ],
                  "usedByServices": [
                    "APPOINTMENT",
                    "USE_OF_FORCE"
                  ],
                  "level": 2,
                  "key": "PVI-PARENT-CHILD"
                },
                {
                  "localName": "Parent Location",
                  "code": "PARENT",
                  "pathHierarchy": "PARENT",
                  "isLeafLevel": false,
                  "usedByGroupedServices": [
                    "ACTIVITIES_APPOINTMENTS"
                  ],
                  "usedByServices": [
                    "APPOINTMENT"
                  ],
                  "level": 1,
                  "key": "PVI-PARENT"
                }
              ],
              "numberOfElements": 2,
              "totalElements": 2,
              "totalPages": 1
            }
          }
         """,
        JsonCompareMode.LENIENT,
      )
  }

  @Test
  fun `parent location not returned when filtering by a service type that does not show parents`() {
    val parentNonRes = repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PARENT",
        localName = "Parent Location",
        locationType = LocationType.AREA,
        serviceTypes = setOf(ServiceType.USE_OF_FORCE),
      ),
    )
    val childNonRes = repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PARENT-CHILD",
        localName = "Child Location",
        locationType = LocationType.LOCATION,
        serviceTypes = setOf(ServiceType.USE_OF_FORCE),
      ),
    )
    parentNonRes.addChildLocation(childNonRes)
    repository.save(parentNonRes)

    // Only the child should be returned
    webTestClient.get().uri("/locations/non-residential/summary/MDI?serviceFamilyType=USE_OF_FORCE")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Parent Location')]").doesNotExist()
      .jsonPath("$.locations.content[?(@.localName == 'Child Location')]").exists()
  }

  @Test
  fun `parent location is returned when filtering by a service type that does show parents`() {
    val parentNonRes = repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PARENT",
        localName = "Parent Location",
        locationType = LocationType.AREA,
        serviceTypes = setOf(ServiceType.VIDEO_LINK),
      ),
    )
    val childNonRes = repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PARENT-CHILD",
        localName = "Child Location",
        locationType = LocationType.LOCATION,
        serviceTypes = setOf(ServiceType.VIDEO_LINK),
      ),
    )
    parentNonRes.addChildLocation(childNonRes)
    repository.save(parentNonRes)

    // Only the child should be returned
    webTestClient.get().uri("/locations/non-residential/summary/MDI?serviceFamilyType=VIDEO_LINK_APPOINTMENTS")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Parent Location')]").exists()
      .jsonPath("$.locations.content[?(@.localName == 'Child Location')]").exists()
  }

  @Test
  fun `can filter by a single service type within a family`() {
    // Both are in the ADJUDICATIONS family, but only the hearing room is used for hearings.
    repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "HEAR",
        localName = "Hearing Room",
        locationType = LocationType.ADJUDICATION_ROOM,
        serviceTypes = setOf(ServiceType.HEARING_LOCATION),
      ),
    )
    repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "INCID",
        localName = "Incident Yard",
        locationType = LocationType.LOCATION,
        serviceTypes = setOf(ServiceType.LOCATION_OF_INCIDENT),
      ),
    )

    // Filtering by the specific service type isolates the hearing room...
    webTestClient.get().uri("/locations/non-residential/summary/MDI?serviceType=HEARING_LOCATION")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Hearing Room')]").exists()
      .jsonPath("$.locations.content[?(@.localName == 'Incident Yard')]").doesNotExist()

    // ...whereas the family filter returns both, which is the limitation this filter removes.
    webTestClient.get().uri("/locations/non-residential/summary/MDI?serviceFamilyType=ADJUDICATIONS")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Hearing Room')]").exists()
      .jsonPath("$.locations.content[?(@.localName == 'Incident Yard')]").exists()
  }

  @Test
  fun `can filter by multiple service types`() {
    repository.save(
      buildNonResidentialLocation(prisonId = "MDI", pathHierarchy = "APPT", localName = "Interview Room", serviceTypes = setOf(ServiceType.APPOINTMENT)),
    )
    repository.save(
      buildNonResidentialLocation(prisonId = "MDI", pathHierarchy = "VISIT", localName = "Visits Hall", serviceTypes = setOf(ServiceType.OFFICIAL_VISITS)),
    )
    repository.save(
      buildNonResidentialLocation(prisonId = "MDI", pathHierarchy = "UOF", localName = "Segregation Unit", serviceTypes = setOf(ServiceType.USE_OF_FORCE)),
    )

    webTestClient.get().uri("/locations/non-residential/summary/MDI?serviceType=APPOINTMENT&serviceType=OFFICIAL_VISITS")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Interview Room')]").exists()
      .jsonPath("$.locations.content[?(@.localName == 'Visits Hall')]").exists()
      .jsonPath("$.locations.content[?(@.localName == 'Segregation Unit')]").doesNotExist()
  }

  @Test
  fun `parent not returned when filtering by a service type whose family does not show parents`() {
    val parentNonRes = repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PARENT",
        localName = "Parent Location",
        locationType = LocationType.AREA,
        serviceTypes = setOf(ServiceType.USE_OF_FORCE),
      ),
    )
    val childNonRes = repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PARENT-CHILD",
        localName = "Child Location",
        locationType = LocationType.LOCATION,
        serviceTypes = setOf(ServiceType.USE_OF_FORCE),
      ),
    )
    parentNonRes.addChildLocation(childNonRes)
    repository.save(parentNonRes)

    webTestClient.get().uri("/locations/non-residential/summary/MDI?serviceType=USE_OF_FORCE")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Parent Location')]").doesNotExist()
      .jsonPath("$.locations.content[?(@.localName == 'Child Location')]").exists()
  }

  @Test
  fun `parent returned when filtering by a parent-editable service type`() {
    val parentNonRes = repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PARENT",
        localName = "Parent Location",
        locationType = LocationType.AREA,
        serviceTypes = setOf(ServiceType.VIDEO_LINK),
      ),
    )
    val childNonRes = repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PARENT-CHILD",
        localName = "Child Location",
        locationType = LocationType.LOCATION,
        serviceTypes = setOf(ServiceType.VIDEO_LINK),
      ),
    )
    parentNonRes.addChildLocation(childNonRes)
    repository.save(parentNonRes)

    webTestClient.get().uri("/locations/non-residential/summary/MDI?serviceType=VIDEO_LINK")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Parent Location')]").exists()
      .jsonPath("$.locations.content[?(@.localName == 'Child Location')]").exists()
  }

  /** A parent with one child per status given, each child used for appointments. */
  private fun parentWithChildren(parentServiceTypes: Set<ServiceType>, vararg childStatuses: LocationStatus): NonResidentialLocation {
    val parent = repository.save(
      buildNonResidentialLocation(
        prisonId = "MDI",
        pathHierarchy = "PARENT",
        localName = "Parent Location",
        locationType = LocationType.AREA,
        serviceTypes = parentServiceTypes,
      ),
    )
    childStatuses.forEachIndexed { index, status ->
      val child = repository.save(
        buildNonResidentialLocation(
          prisonId = "MDI",
          pathHierarchy = "PARENT-CHILD$index",
          localName = "Child Location $index",
          status = status,
          serviceTypes = setOf(ServiceType.APPOINTMENT),
        ),
      )
      parent.addChildLocation(child)
    }
    return repository.save(parent)
  }

  @Test
  fun `a location whose children have all been archived is a leaf, and shows all its services`() {
    // Internal movements is not shown against a parent, so before MAPB-1209 this location appeared as a
    // parent using only appointments, and would have dropped out of a leaf-only list altogether.
    val parent = parentWithChildren(
      setOf(ServiceType.APPOINTMENT, ServiceType.INTERNAL_MOVEMENTS),
      LocationStatus.ARCHIVED,
      LocationStatus.ARCHIVED,
    )

    webTestClient.get().uri("/locations/non-residential/summary/MDI?filterParents=true")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Parent Location')].isLeafLevel").isEqualTo(true)

    // A service that is never shown against a parent restricts the list to leaves; this location is one
    webTestClient.get().uri("/locations/non-residential/summary/MDI?serviceType=INTERNAL_MOVEMENTS")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Parent Location')]").exists()

    webTestClient.get().uri("/locations/non-residential/${parent.id}")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.isLeafLevel").isEqualTo(true)
      .jsonPath("$.usedByServices").isEqualTo(listOf("APPOINTMENT", "INTERNAL_MOVEMENTS"))
      .jsonPath("$.canBeHiddenFromList").isEqualTo(false)
  }

  @Test
  fun `a location with an inactive child is still a parent`() {
    parentWithChildren(setOf(ServiceType.APPOINTMENT), LocationStatus.INACTIVE)

    webTestClient.get().uri("/locations/non-residential/summary/MDI?filterParents=true")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Parent Location')]").doesNotExist()
      .jsonPath("$.locations.content[?(@.localName == 'Child Location 0')]").exists()
  }

  @Test
  fun `a location with one live child among archived ones is still a parent`() {
    parentWithChildren(setOf(ServiceType.APPOINTMENT), LocationStatus.ARCHIVED, LocationStatus.ACTIVE)

    webTestClient.get().uri("/locations/non-residential/summary/MDI?filterParents=true")
      .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.locations.content[?(@.localName == 'Parent Location')]").doesNotExist()
      .jsonPath("$.locations.content[?(@.localName == 'Child Location 1')]").exists()
  }
}
