package uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository

import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.core.io.ClassPathResource
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.locationsinsideprison.integration.TestBase
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LocationAttribute
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.NonResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ServiceType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.TransactionType
import java.util.UUID

/**
 * Runs V1_119 (MAPB-1208) against seeded data. Flyway has already applied it to an empty database by the time the
 * test starts, so the script is run again here, which is safe because it only acts on VIDEO_ENABLED rows.
 *
 * VIDEO_ENABLED is no longer a ServiceType, so the rows the migration removes are written with SQL, and the
 * locations are only loaded through JPA once the migration has run.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional
class RemoveVideoEnabledServiceMigrationTest : TestBase() {

  @Autowired
  lateinit var repository: LocationRepository

  @Autowired
  lateinit var jdbcTemplate: JdbcTemplate

  @Autowired
  lateinit var entityManager: EntityManager

  @BeforeEach
  fun setUp() {
    repository.deleteAll()
  }

  @Test
  fun `removes the Video enabled service, keeps the other services and records the removal in history`() {
    val mdiRoom = room("MDI", "VISITS", ServiceType.OFFICIAL_VISITS)
    val leiRoom = room("LEI", "VIDEO", ServiceType.VIDEO_LINK)
    val untouched = room("MDI", "HEARING", ServiceType.HEARING_LOCATION)
    addVideoEnabled(mdiRoom)
    addVideoEnabled(leiRoom)

    runMigration()

    assertThat(
      jdbcTemplate.queryForObject("select count(*) from service_usage where service_type = 'VIDEO_ENABLED'", Int::class.java),
    ).isZero()

    val mdi = load(mdiRoom)
    assertThat(mdi.services.map { it.serviceType }).containsExactly(ServiceType.OFFICIAL_VISITS)
    assertThat(mdi.updatedBy).isEqualTo("LOCATIONS_INSIDE_PRISON_API")
    assertThat(mdi.serviceHistory()).singleElement().satisfies({
      assertThat(it.oldValue).isEqualTo("Video enabled")
      assertThat(it.newValue).isNull()
      assertThat(it.amendedBy).isEqualTo("LOCATIONS_INSIDE_PRISON_API")
      assertThat(it.linkedTransaction?.transactionType).isEqualTo(TransactionType.LOCATION_UPDATE_NON_RESI)
      assertThat(it.linkedTransaction?.prisonId).isEqualTo("MDI")
    })

    val lei = load(leiRoom)
    assertThat(lei.services.map { it.serviceType }).containsExactly(ServiceType.VIDEO_LINK)
    assertThat(lei.serviceHistory()).singleElement().satisfies({
      assertThat(it.linkedTransaction?.prisonId).isEqualTo("LEI")
    })

    val other = load(untouched)
    assertThat(other.services.map { it.serviceType }).containsExactly(ServiceType.HEARING_LOCATION)
    assertThat(other.serviceHistory()).isEmpty()
    assertThat(other.updatedBy).isNotEqualTo("LOCATIONS_INSIDE_PRISON_API")
  }

  @Test
  fun `changes nothing when no location has the Video enabled service`() {
    val room = room("MDI", "VISITS", ServiceType.OFFICIAL_VISITS)
    val transactionsBefore = jdbcTemplate.queryForObject("select count(*) from linked_transaction", Int::class.java)

    runMigration()

    assertThat(jdbcTemplate.queryForObject("select count(*) from linked_transaction", Int::class.java)).isEqualTo(transactionsBefore)
    val loaded = load(room)
    assertThat(loaded.services.map { it.serviceType }).containsExactly(ServiceType.OFFICIAL_VISITS)
    assertThat(loaded.serviceHistory()).isEmpty()
  }

  private fun room(prisonId: String, code: String, serviceType: ServiceType): UUID = repository.saveAndFlush(
    buildNonResidentialLocation(prisonId = prisonId, pathHierarchy = code, localName = code, serviceTypes = setOf(serviceType)),
  ).id!!

  private fun addVideoEnabled(locationId: UUID) {
    jdbcTemplate.update("insert into service_usage (location_id, service_type) values (?, 'VIDEO_ENABLED')", locationId)
  }

  private fun runMigration() {
    entityManager.flush()
    entityManager.clear()
    jdbcTemplate.execute(ClassPathResource("db/migration/V1_119__remove_video_enabled_service.sql").getContentAsString(Charsets.UTF_8))
  }

  private fun load(id: UUID) = repository.findById(id).get() as NonResidentialLocation

  private fun NonResidentialLocation.serviceHistory() = getHistoryAsList().filter { it.attributeName == LocationAttribute.USED_BY_SERVICE }
}
