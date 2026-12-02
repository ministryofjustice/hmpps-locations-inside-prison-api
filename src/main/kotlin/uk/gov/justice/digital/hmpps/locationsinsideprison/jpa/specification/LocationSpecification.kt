package uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.specification

import jakarta.persistence.criteria.Expression
import jakarta.persistence.criteria.JoinType
import org.springframework.data.jpa.domain.Specification
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.Location
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LocationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.NonResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.NonResidentialUsage
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.NonResidentialUsageType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ServiceType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ServiceUsage

fun filterByPrisonId(prisonId: String) = NonResidentialLocation::prisonId.buildSpecForEqualTo(prisonId)

fun filterByLocalName(localName: String) = NonResidentialLocation::localName.buildSpecForLike(localName)

/**
 * Locations with no child location still in use (active or inactive). A child that has been archived does
 * not count, so a location whose children have all been archived is treated as a leaf. This is the same
 * rule as [NonResidentialLocation.isLeafLevel], so the list and the location's own details agree (MAPB-1209).
 *
 * The children are counted and the count compared with zero, rather than using NOT EXISTS, so that the check
 * stays a lookup through the parent_id index even inside an OR, as the list counts use it. Postgres can turn
 * an EXISTS inside an OR into a read of the whole location table (see [excludePropertyStorage], MAPB-1211).
 */
fun filterByIsLeaf(): Specification<NonResidentialLocation> = Specification { root, query, cb ->
  val sub = query.subquery(Long::class.java)
  val child = sub.from(Location::class.java)
  sub.select(cb.count(child))
  sub.where(
    cb.equal(child.get<Location>("parent"), root),
    cb.notEqual(child.get<LocationStatus>("status"), LocationStatus.ARCHIVED),
  )
  cb.equal(sub, 0L)
}

/**
 * The locations the non-residential locations list is drawn from, before any status, service, name or
 * type filter: the prison's non-residential locations other than RTU, less property storage unless
 * [includeProperty], and only leaf locations when [filterParents]. Shared by the list and its counts so
 * that the two always agree.
 */
fun filterToNonResidentialList(
  prisonId: String,
  filterParents: Boolean = false,
  includeProperty: Boolean = false,
): Specification<NonResidentialLocation> = Specification.allOf(
  buildList {
    add(filterByPrisonId(prisonId))
    if (filterParents) {
      add(filterByIsLeaf())
    }
    add(excludeByCode("RTU"))
    if (!includeProperty) {
      add(excludePropertyStorage())
    }
  },
)

fun excludeByCode(code: String) = NonResidentialLocation::code.buildSpecForNotEqualTo(code)
fun excludeByLocationType(locationType: LocationType) = NonResidentialLocation::locationType.buildSpecForNotEqualTo(locationType)
fun excludeByStatus(status: LocationStatus) = NonResidentialLocation::status.buildSpecForNotEqualTo(status)

/**
 * Excludes property storage, which is managed in the prisoner property service rather than as a
 * non-residential location. Two kinds of location are left out:
 *
 *  - those that can only store property, i.e. whose sole non-residential usage is
 *    [NonResidentialUsageType.PROPERTY] (MAPB-647). A location with a PROPERTY usage alongside at least
 *    one other usage (used for property *and* another service) is kept;
 *  - boxes and shelves with no usage and no service at all (MAPB-923). These are property boxes and
 *    valuables shelves that have lost their PROPERTY usage - NOMIS drops a location's usages when it is
 *    deactivated, and many legacy property boxes never had one - so the rule above cannot recognise them.
 *    In preprod they were over 3,000 "PROPERTY BOX", "BULK" and "VALUABLES" locations, most of them
 *    active. A box or shelf used for anything else is kept.
 *
 * The checks count each location's usages and services and compare the count with zero, rather than
 * using EXISTS. Inside NOT (... OR ...) Postgres turns an EXISTS into a read of the whole
 * non_residential_usage and service_usage tables, for every prison, on every query: about 200 ms each
 * time, whatever the size of the prison. A subquery that returns a count is instead looked up for each
 * location through the location_id indexes, which takes a few milliseconds (MAPB-1211).
 */
fun excludePropertyStorage(): Specification<NonResidentialLocation> = Specification { root, query, cb ->
  fun usageCount(propertyMatch: Boolean?): Expression<Long> {
    val sub = query.subquery(Long::class.java)
    val usage = sub.from(NonResidentialUsage::class.java)
    sub.select(cb.count(usage))
    val typeMatch = cb.equal(usage.get<NonResidentialUsageType>("usageType"), NonResidentialUsageType.PROPERTY)
    val forThisLocation = cb.equal(usage.get<Location>("location"), root)
    sub.where(
      when (propertyMatch) {
        null -> forThisLocation
        true -> cb.and(forThisLocation, typeMatch)
        false -> cb.and(forThisLocation, cb.not(typeMatch))
      },
    )
    return sub
  }
  fun serviceCount(): Expression<Long> {
    val sub = query.subquery(Long::class.java)
    val service = sub.from(ServiceUsage::class.java)
    sub.select(cb.count(service))
    sub.where(cb.equal(service.get<Location>("location"), root))
    return sub
  }
  val propertyOnly = cb.and(
    cb.greaterThan(usageCount(propertyMatch = true), 0L),
    cb.equal(usageCount(propertyMatch = false), 0L),
  )
  val unusedPropertyStore = cb.and(
    root.get<LocationType>("locationType").`in`(LocationType.BOX, LocationType.SHELF),
    cb.equal(usageCount(propertyMatch = null), 0L),
    cb.equal(serviceCount(), 0L),
  )
  cb.not(cb.or(propertyOnly, unusedPropertyStore))
}

fun filterByStatuses(statuses: Collection<LocationStatus>) = NonResidentialLocation::status.buildSpecForIn(statuses)
fun filterByStatuses(vararg statuses: LocationStatus) = filterByStatuses(statuses.toList())

/**
 * Matches locations on their status, treating a location a user has hidden from the list as though
 * it were archived: it is returned only when [LocationStatus.ARCHIVED] is asked for, and never
 * under its own status. The location itself is untouched - this only governs where it shows up in
 * the non-residential list.
 */
fun filterByStatusesTreatingHiddenAsArchived(statuses: Collection<LocationStatus>): Specification<NonResidentialLocation> = Specification { root, _, cb ->
  val hiddenFromList = root.get<Boolean>("hiddenFromList")
  val hidden = cb.isTrue(hiddenFromList)
  val notHidden = cb.or(cb.isNull(hiddenFromList), cb.isFalse(hiddenFromList))
  val matchesOwnStatus = cb.and(notHidden, root.get<LocationStatus>("status").`in`(statuses))

  if (LocationStatus.ARCHIVED in statuses) cb.or(hidden, matchesOwnStatus) else matchesOwnStatus
}

fun filterByTypes(locationType: Collection<LocationType>) = NonResidentialLocation::locationType.buildSpecForIn(locationType)
fun filterByTypes(vararg locationType: LocationType) = filterByTypes(locationType.toList())

fun filterByServiceTypes(serviceTypes: Collection<ServiceType>): Specification<NonResidentialLocation> = Specification { root, query, criteriaBuilder ->
  if (serviceTypes.isEmpty()) {
    return@Specification criteriaBuilder.conjunction()
  }

  // Joining a @OneToMany produces duplicates unless we mark the query as distinct.
  query.distinct(true)

  val servicesJoin = root.join<NonResidentialLocation, ServiceUsage>("services", JoinType.INNER)
  servicesJoin.get<ServiceType>("serviceType").`in`(serviceTypes)
}
fun filterByServiceTypes(vararg serviceTypes: ServiceType) = filterByServiceTypes(serviceTypes.toList())
