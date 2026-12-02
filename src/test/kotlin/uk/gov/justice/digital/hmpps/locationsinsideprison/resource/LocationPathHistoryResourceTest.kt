package uk.gov.justice.digital.hmpps.locationsinsideprison.resource

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.transaction.support.TransactionTemplate
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.Location
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PatchResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.CommonDataTestBase
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.EXPECTED_USERNAME
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LocationAttribute
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ResidentialLocationType
import uk.gov.justice.hmpps.test.kotlin.auth.WithMockAuthUser
import java.util.UUID

/**
 * A new code or parent changes the full code of a location and of everything below it. The history records the old
 * and new full code, so a restructured cell shows what it used to be called, and a type change is recorded
 * (MAPA-548).
 */
@WithMockAuthUser(username = EXPECTED_USERNAME)
@DisplayName("PATCH /locations/residential/{id} history of code, parent and type changes")
class LocationPathHistoryResourceTest : CommonDataTestBase() {

  private fun patch(id: UUID, request: PatchResidentialLocationRequest) {
    webTestClient.patch().uri("/locations/residential/$id")
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
      .header("Content-Type", "application/json")
      .bodyValue(jsonString(request))
      .exchange()
      .expectStatus().isOk
  }

  private fun recorded(id: UUID, attribute: LocationAttribute) = TransactionTemplate(transactionManager).execute {
    repository.findById(id).get().getHistoryAsList()
      .filter { it.attributeName == attribute }
      .map { it.oldValue to it.newValue }
  }!!

  private fun shownHistory(id: UUID) = webTestClient.get().uri("/locations/$id?includeHistory=true")
    .headers(setAuthorisation(roles = listOf("ROLE_VIEW_LOCATIONS")))
    .exchange()
    .expectStatus().isOk
    .expectBody(Location::class.java)
    .returnResult().responseBody!!
    .changeHistory!!
    .map { Triple(it.attribute, it.oldValues, it.newValues) }

  @Test
  fun `a cell given a new code on another landing records and shows its old and new full code`() {
    patch(cell1.id!!, PatchResidentialLocationRequest(code = "005", parentId = landingZ2.id))

    assertThat(recorded(cell1.id!!, LocationAttribute.LOCATION_PATH)).containsExactly("Z-1-001" to "Z-2-005")
    assertThat(shownHistory(cell1.id!!)).contains(Triple("Location", listOf("Z-1-001"), listOf("Z-2-005")))
  }

  @Test
  fun `a landing moved up to a wing records the new full code on itself and on every location below it`() {
    patch(landingZ1.id!!, PatchResidentialLocationRequest(code = "Q", removeParent = true, locationType = ResidentialLocationType.WING))

    assertThat(recorded(landingZ1.id!!, LocationAttribute.LOCATION_PATH)).containsExactly("Z-1" to "Q")
    assertThat(recorded(cell1.id!!, LocationAttribute.LOCATION_PATH)).containsExactly("Z-1-001" to "Q-001")
    assertThat(recorded(cell2.id!!, LocationAttribute.LOCATION_PATH)).containsExactly("Z-1-002" to "Q-002")
    assertThat(recorded(archivedCell.id!!, LocationAttribute.LOCATION_PATH)).containsExactly("Z-1-003" to "Q-003")
    assertThat(recorded(store.id!!, LocationAttribute.LOCATION_PATH)).containsExactly("Z-1-01S" to "Q-01S")
  }

  @Test
  fun `a type change made by PATCH is recorded and shown`() {
    patch(landingZ1.id!!, PatchResidentialLocationRequest(code = "Q", removeParent = true, locationType = ResidentialLocationType.WING))

    assertThat(recorded(landingZ1.id!!, LocationAttribute.LOCATION_TYPE)).containsExactly("Landing" to "Wing")
    assertThat(shownHistory(landingZ1.id!!)).contains(Triple("Location type", listOf("Landing"), listOf("Wing")))
  }

  @Test
  fun `a landing moved to the top level without a new code gets the right full code`() {
    patch(landingZ1.id!!, PatchResidentialLocationRequest(removeParent = true, locationType = ResidentialLocationType.WING))

    val moved = TransactionTemplate(transactionManager).execute { repository.findById(landingZ1.id!!).get().getPathHierarchy() }
    assertThat(moved).isEqualTo("1")
    assertThat(recorded(cell1.id!!, LocationAttribute.LOCATION_PATH)).containsExactly("Z-1-001" to "1-001")
  }

  @Test
  fun `a change that keeps the code and parent records no full code change`() {
    patch(cell1.id!!, PatchResidentialLocationRequest(code = "001", parentId = landingZ1.id, localName = "Corner cell"))

    assertThat(recorded(cell1.id!!, LocationAttribute.LOCATION_PATH)).isEmpty()
  }
}
