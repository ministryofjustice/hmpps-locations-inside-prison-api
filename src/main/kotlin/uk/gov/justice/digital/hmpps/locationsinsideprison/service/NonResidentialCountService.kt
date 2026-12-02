package uk.gov.justice.digital.hmpps.locationsinsideprison.service

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.persistence.EntityManager
import jakarta.persistence.criteria.CriteriaBuilder
import jakarta.persistence.criteria.CriteriaQuery
import jakarta.persistence.criteria.Predicate
import jakarta.persistence.criteria.Root
import org.springframework.data.jpa.domain.Specification
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.NonResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ServiceType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ServiceUsage
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.specification.filterByIsLeaf
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.specification.filterByStatusesTreatingHiddenAsArchived
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.specification.filterToNonResidentialList

/**
 * The numbers shown next to the status and service filters on the non-residential locations list, worked
 * out with two grouped queries rather than one query per filter option (MAPB-1210).
 *
 * Each number is the total the summary endpoint ([NonResidentialService.getNonResidentialLocationSummaryForPrison])
 * would return for that one filter option, with no name or type filter.
 */
@Service
@Transactional(readOnly = true)
class NonResidentialCountService(
  private val entityManager: EntityManager,
) {

  fun getNonResidentialLocationCountsForPrison(prisonId: String, filterParents: Boolean = false): NonResidentialCounts {
    val listed = filterToNonResidentialList(prisonId = prisonId, filterParents = filterParents)
    return NonResidentialCounts(
      prisonId = prisonId,
      statuses = countByStatus(listed),
      serviceTypes = countByServiceType(listed, filterParents),
    )
  }

  /**
   * As the list filtered by a single status: a location hidden from the list counts as ARCHIVED, whatever its
   * own status (see [filterByStatusesTreatingHiddenAsArchived]).
   */
  private fun countByStatus(listed: Specification<NonResidentialLocation>): Map<LocationStatus, Long> {
    val cb = entityManager.criteriaBuilder
    val query = cb.createTupleQuery()
    val root = query.from(NonResidentialLocation::class.java)
    val status = root.get<LocationStatus>("status")
    val hiddenFromList = root.get<Boolean>("hiddenFromList")

    query.multiselect(status, hiddenFromList, cb.count(root))
    query.where(*predicates(root, query, cb, listed))
    query.groupBy(status, hiddenFromList)

    val counts = LocationStatus.entries.associateWith { 0L }.toMutableMap()
    entityManager.createQuery(query).resultList.forEach { row ->
      val shownAs = if (row.get(1) == true) LocationStatus.ARCHIVED else row.get(0, LocationStatus::class.java)
      counts.merge(shownAs, row.get(2) as Long) { a, b -> a + b }
    }
    return counts
  }

  /**
   * As the list filtered by a single service and by the ACTIVE, INACTIVE and ARCHIVED statuses together. A
   * parent location only shows the services that can be edited on a parent, so for any other service only
   * leaf locations are counted, as the summary endpoint does. With [filterParents] every location counted is
   * already a leaf.
   *
   * Counting rows of the join needs no DISTINCT: service_usage has a unique index on (location_id,
   * service_type), so a location appears at most once for each service.
   */
  private fun countByServiceType(listed: Specification<NonResidentialLocation>, filterParents: Boolean): Map<ServiceType, Long> {
    val cb = entityManager.criteriaBuilder
    val query = cb.createTupleQuery()
    val root = query.from(NonResidentialLocation::class.java)
    val serviceType = root.join<NonResidentialLocation, ServiceUsage>("services").get<ServiceType>("serviceType")
    val shownOnParents = ServiceType.entries.filter { it.serviceFamily.editableInParent }

    query.multiselect(serviceType, cb.count(root))
    val conditions = predicates(root, query, cb, listed, filterByStatusesTreatingHiddenAsArchived(SERVICE_COUNT_STATUSES)).toMutableList()
    if (!filterParents) {
      conditions.add(cb.or(serviceType.`in`(shownOnParents), filterByIsLeaf().toPredicate(root, query, cb)))
    }
    query.where(*conditions.toTypedArray())
    query.groupBy(serviceType)

    val counts = ServiceType.entries.associateWith { 0L }.toMutableMap()
    entityManager.createQuery(query).resultList.forEach { row ->
      counts[row.get(0, ServiceType::class.java)] = row.get(1) as Long
    }
    return counts
  }

  private fun predicates(
    root: Root<NonResidentialLocation>,
    query: CriteriaQuery<*>,
    cb: CriteriaBuilder,
    vararg specifications: Specification<NonResidentialLocation>,
  ): Array<Predicate> = specifications.mapNotNull { it.toPredicate(root, query, cb) }.toTypedArray()

  companion object {
    /** The statuses the UI asks for when it counts locations by service */
    private val SERVICE_COUNT_STATUSES = listOf(LocationStatus.ACTIVE, LocationStatus.INACTIVE, LocationStatus.ARCHIVED)
  }
}

@Schema(description = "Numbers of locations in a prison's non-residential locations list, by status and by service")
data class NonResidentialCounts(
  @param:Schema(description = "Prison Id", example = "MDI", required = true)
  val prisonId: String,
  @param:Schema(
    description = "Number of locations with each status. A location hidden from the list counts as ARCHIVED, " +
      "as it does when the list is filtered by status.",
    example = "{\"ACTIVE\": 120, \"INACTIVE\": 8, \"ARCHIVED\": 15, \"DRAFT\": 0}",
    required = true,
  )
  val statuses: Map<LocationStatus, Long>,
  @param:Schema(
    description = "Number of active, inactive and archived locations used by each service. A parent location is " +
      "counted only for services that can be edited on a parent (activities and appointments, and video link).",
    example = "{\"APPOINTMENT\": 40, \"USE_OF_FORCE\": 35}",
    required = true,
  )
  val serviceTypes: Map<ServiceType, Long>,
)
