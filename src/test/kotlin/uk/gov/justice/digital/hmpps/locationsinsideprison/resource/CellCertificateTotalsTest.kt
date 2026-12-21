package uk.gov.justice.digital.hmpps.locationsinsideprison.resource

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.reactive.server.expectBody
import org.springframework.transaction.support.TransactionTemplate
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.ApproveCertificationRequestDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CellCertificateDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CellCertificateLocationDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.Location
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PatchResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.CommonDataTestBase
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.EXPECTED_USERNAME
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ConvertedCellType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ResidentialLocationType
import uk.gov.justice.hmpps.test.kotlin.auth.WithMockAuthUser
import java.util.UUID

/**
 * Leeds starts with wing A: landings A-1 and A-2, each with three cells of working capacity 1, maximum capacity 2 and
 * CNA 1, all on the current certificate.
 */
@DisplayName("Cell certificate totals match the cells listed below them (MAPA-568)")
@WithMockAuthUser(username = EXPECTED_USERNAME)
class CellCertificateTotalsTest : CommonDataTestBase() {

  @Autowired
  private lateinit var jdbcTemplate: JdbcTemplate

  @BeforeEach
  fun baselineLeeds() {
    baselinePrison("LEI")
    assertThat(currentCertificate().totals()).isEqualTo(Totals(6, 12, 6))
  }

  @Test
  fun `a baseline after a wing is split counts the moved cells once and leaves out archived cells`() {
    splitWingAAndArchiveCell()

    baselinePrison("LEI")

    val certificate = currentCertificate()
    certificate.assertTotalsMatchCells()
    assertThat(certificate.locations!!.map { it.pathHierarchy }).containsExactly("A", "W")
    assertThat(certificate.row("A").totals()).isEqualTo(Totals(2, 4, 2))
    assertThat(certificate.row("A-1").totals()).isEqualTo(Totals(2, 4, 2))
    assertThat(certificate.row("W").totals()).isEqualTo(Totals(3, 6, 3))
    assertThat(certificate.totals()).isEqualTo(Totals(5, 10, 5))
  }

  @Test
  fun `an approval elsewhere in the prison after a wing is split also corrects the totals`() {
    splitWingAAndArchiveCell()

    approve(changeCapacity("LEI-W-001", workingCapacity = 2, temporary = false).pendingApprovalRequestId!!)

    val certificate = currentCertificate()
    certificate.assertTotalsMatchCells()
    assertThat(certificate.row("A").totals()).isEqualTo(Totals(2, 4, 2))
    assertThat(certificate.row("W").totals()).isEqualTo(Totals(4, 6, 3))
    assertThat(certificate.totals()).isEqualTo(Totals(6, 10, 5))
  }

  @Test
  fun `a baseline keeps the certified figures of a cell whose capacity has been changed temporarily`() {
    changeCapacity("LEI-A-1-001", workingCapacity = 2, temporary = true)

    baselinePrison("LEI")

    val certificate = currentCertificate()
    certificate.assertTotalsMatchCells()
    assertThat(certificate.row("A-1-001").totals()).isEqualTo(Totals(1, 2, 1))
    assertThat(certificate.totals()).isEqualTo(Totals(6, 12, 6))
  }

  @Test
  fun `an approval for one cell does not count a temporary change to the cell next to it in the landing total`() {
    changeCapacity("LEI-A-1-001", workingCapacity = 2, temporary = true)

    approve(changeCapacity("LEI-A-1-002", workingCapacity = 2, temporary = false).pendingApprovalRequestId!!)

    val certificate = currentCertificate()
    certificate.assertTotalsMatchCells()
    assertThat(certificate.row("A-1-001").workingCapacity).isEqualTo(1)
    assertThat(certificate.row("A-1-002").workingCapacity).isEqualTo(2)
    assertThat(certificate.row("A-1").totals()).isEqualTo(Totals(4, 6, 3))
    assertThat(certificate.row("A").totals()).isEqualTo(Totals(7, 12, 6))
  }

  @Test
  fun `a room converted from a cell is not counted, even if the certificate still gives it a CNA`() {
    withoutApproval {
      prisonerSearchMockServer.stubSearchByLocations("LEI", listOf("A-1-001"), false)
      put(
        "/locations/${idOf("LEI-A-1-001")}/convert-cell-to-non-res-cell",
        LocationResidentialResource.ConvertCellToNonResidentialLocationRequest(convertedCellType = ConvertedCellType.OFFICE),
      )
      cellCertificateRepository.deleteAll()
    }
    // Rooms converted before MAP-3056 could be certified with a CNA, and are still on some certificates (MAPA-476)
    val rowsChanged = TransactionTemplate(transactionManager).execute {
      jdbcTemplate.update("update cell_certificate_location set certified_normal_accommodation = 1 where path_hierarchy = 'A-1-001'")
    }
    assertThat(rowsChanged).isEqualTo(1)

    baselinePrison("LEI")

    val certificate = currentCertificate()
    assertThat(certificate.row("A-1-001").convertedCellType).isEqualTo(ConvertedCellType.OFFICE)
    assertThat(certificate.row("A-1-001").certifiedNormalAccommodation).isEqualTo(1)
    assertThat(certificate.row("A-1").totals()).isEqualTo(Totals(2, 4, 2))
    assertThat(certificate.totals()).isEqualTo(Totals(5, 10, 5))
  }

  /** Landing A-2 becomes wing W, keeping its three cells, and cell A-1-003 is archived. */
  private fun splitWingAAndArchiveCell() = withoutApproval {
    webTestClient.patch().uri("/locations/residential/${idOf("LEI-A-2")}")
      .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
      .header("Content-Type", "application/json")
      .bodyValue(jsonString(PatchResidentialLocationRequest(code = "W", removeParent = true, locationType = ResidentialLocationType.WING)))
      .exchange()
      .expectStatus().isOk

    prisonerSearchMockServer.stubSearchByLocations("LEI", listOf("A-1-003"), false)
    put("/locations/${idOf("LEI-A-1-003")}/deactivate/permanent", mapOf("reason" to "Demolished"))
  }

  private fun withoutApproval(change: () -> Unit) {
    setApprovalRequired("INACTIVE")
    change()
    setApprovalRequired("ACTIVE")
  }

  private fun setApprovalRequired(status: String) = webTestClient.put().uri("/prison-configuration/LEI/certification-approval-required/$status")
    .headers(setAuthorisation(roles = listOf("ROLE_LOCATION_CONFIG_ADMIN")))
    .exchange()
    .expectStatus().isOk

  private fun changeCapacity(key: String, workingCapacity: Int, temporary: Boolean): Location {
    prisonerSearchMockServer.stubSearchByLocations("LEI", listOf(key.removePrefix("LEI-")), false)
    return put(
      "/locations/${idOf(key)}/capacity",
      CapacityChangeRequest(
        workingCapacity = workingCapacity,
        maxCapacity = 2,
        certifiedNormalAccommodation = 1,
        temporaryWorkingCapacityChange = temporary,
      ),
    ).expectBody<Location>().returnResult().responseBody!!
  }

  private fun approve(approvalRequestId: UUID) = webTestClient.put().uri("/certification/location/approve")
    .headers(setAuthorisation(roles = listOf("ROLE_LOCATION_CERTIFICATION")))
    .header("Content-Type", "application/json")
    .bodyValue(jsonString(ApproveCertificationRequestDto(approvalRequestReference = approvalRequestId)))
    .exchange()
    .expectStatus().isOk

  private fun put(uri: String, body: Any) = webTestClient.put().uri(uri)
    .headers(setAuthorisation(roles = listOf("ROLE_MAINTAIN_LOCATIONS"), scopes = listOf("write")))
    .header("Content-Type", "application/json")
    .bodyValue(jsonString(body))
    .exchange()
    .expectStatus().isOk

  private fun idOf(key: String): UUID = repository.findOneByKey(key)!!.id!!

  private fun currentCertificate(): CellCertificateDto = webTestClient.get().uri("/cell-certificates/prison/LEI/current")
    .headers(setAuthorisation(roles = listOf("ROLE_LOCATION_CERTIFICATION")))
    .exchange()
    .expectStatus().isOk
    .expectBody<CellCertificateDto>()
    .returnResult().responseBody!!

  private data class Totals(val workingCapacity: Int, val maxCapacity: Int, val certifiedNormalAccommodation: Int) {
    operator fun plus(other: Totals) = Totals(
      workingCapacity + other.workingCapacity,
      maxCapacity + other.maxCapacity,
      certifiedNormalAccommodation + other.certifiedNormalAccommodation,
    )
  }

  private fun CellCertificateDto.row(path: String) = findLocationInCertificate(path)!!

  private fun CellCertificateDto.totals() = Totals(totalWorkingCapacity, totalMaxCapacity, totalCertifiedNormalAccommodation)

  private fun CellCertificateLocationDto.totals() = Totals(workingCapacity ?: 0, maxCapacity ?: 0, certifiedNormalAccommodation ?: 0)

  private fun CellCertificateDto.assertTotalsMatchCells() {
    fun check(row: CellCertificateLocationDto): Totals {
      val rowsBelow = row.subLocations.orEmpty()
      if (rowsBelow.isNotEmpty()) {
        assertThat(row.totals()).describedAs(row.pathHierarchy).isEqualTo(rowsBelow.map { check(it) }.reduce(Totals::plus))
      }
      return row.totals()
    }
    assertThat(totals()).describedAs("prison").isEqualTo(locations!!.map { check(it) }.reduce(Totals::plus))
  }
}
