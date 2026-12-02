package uk.gov.justice.digital.hmpps.locationsinsideprison.jpa

import jakarta.persistence.CascadeType
import jakarta.persistence.DiscriminatorValue
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.NamedAttributeNode
import jakarta.persistence.NamedEntityGraph
import jakarta.persistence.NamedEntityGraphs
import jakarta.persistence.OneToMany
import org.hibernate.annotations.SortNatural
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LegacyLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.NomisSyncLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.NonResidentialUsageDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PatchLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PatchNonResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PropertyLocationDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.formatLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.NonResidentialLocationDTO
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.*
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.Location as LocationDto

@NamedEntityGraphs(
  value = [
    NamedEntityGraph(
      name = "non.residential.location.graph",
      attributeNodes = [
        NamedAttributeNode("parent"),
        NamedAttributeNode("childLocations"),
        NamedAttributeNode("nonResidentialUsages"),
        NamedAttributeNode("services"),
      ],
    ),
  ],
)
@Entity
@DiscriminatorValue("NON_RESIDENTIAL")
class NonResidentialLocation(
  id: UUID? = null,
  code: String,
  pathHierarchy: String,
  locationType: LocationType,
  prisonId: String,
  status: LocationStatus,
  parent: Location? = null,
  localName: String? = null,
  comments: String? = null,
  orderWithinParentLocation: Int? = 1,
  deactivatedDate: LocalDateTime? = null,
  deactivatedReason: DeactivatedReason? = null,
  proposedReactivationDate: LocalDate? = null,
  childLocations: SortedSet<Location>,
  whenCreated: LocalDateTime,
  createdBy: String,

  @OneToMany(mappedBy = "location", fetch = FetchType.LAZY, cascade = [CascadeType.ALL], orphanRemoval = true)
  @SortNatural
  private val nonResidentialUsages: SortedSet<NonResidentialUsage> = sortedSetOf(),

  @OneToMany(mappedBy = "location", fetch = FetchType.LAZY, cascade = [CascadeType.ALL], orphanRemoval = true)
  @SortNatural
  val services: SortedSet<ServiceUsage> = sortedSetOf(),

  private var internalMovementAllowed: Boolean? = false,

  /**
   * Whether this location has been removed from the non-residential locations list by a user.
   * Purely a display concern for that service - see [hideFromList]. Non-null: the column is shared
   * across the single location table, so it is nullable at DB level for non-non-residential rows,
   * but a CHECK constraint keeps it populated for non-residential ones (see migration V1_98).
   */
  private var hiddenFromList: Boolean = false,
) : Location(
  id = id,
  code = code,
  pathHierarchy = pathHierarchy,
  locationType = locationType,
  prisonId = prisonId,
  parent = parent,
  localName = localName,
  comments = comments,
  orderWithinParentLocation = orderWithinParentLocation,
  status = status,
  deactivatedDate = deactivatedDate,
  deactivatedReason = deactivatedReason,
  proposedReactivationDate = proposedReactivationDate,
  childLocations = childLocations,
  whenCreated = whenCreated,
  whenUpdated = whenCreated,
  updatedBy = createdBy,
) {

  fun toUsageTypes() = nonResidentialUsages.map { it.usageType }

  /** Capacity of this location's PROPERTY usage (how many property containers it can hold), or null if it has no PROPERTY usage. */
  fun getPropertyCapacity(): Int? = nonResidentialUsages.find { it.usageType == NonResidentialUsageType.PROPERTY }?.capacity

  fun toPropertyLocationDto() = PropertyLocationDto(
    id = id!!,
    prisonId = prisonId,
    code = getLocationCode(),
    pathHierarchy = getPathHierarchy(),
    localName = localName?.let { formatLocation(it) },
    locationType = locationType,
    capacity = getPropertyCapacity(),
  )

  override fun isNonResidential() = true

  override fun hasDeactivatedParent() = false

  // A non-residential location's status reflects only its own state, never an ancestor's. The base
  // implementation walks up the tree and treats a location under an archived parent as archived,
  // but non-residential children are independent of their parents (see MAPB-670, and
  // hasDeactivatedParent above which already ignores inactive parents) - so consider only own status.
  override fun isPermanentlyDeactivated() = isArchived()

  // A non-residential location is a parent only while at least one child is still in use (active or
  // inactive). Children are independent of their parent here (see above), so once every child has been
  // archived the location is in practice a single location again: it is listed, shows all its services, and
  // is archived rather than hidden, like any other leaf (MAPB-1209). filterByIsLeaf applies the same rule
  // to the list query.
  override fun isLeafLevel() = childLocations.all { it.isArchived() }

  fun isHiddenFromList() = hiddenFromList

  /**
   * Whether a user may remove this location from the non-residential locations list. Only parent
   * locations qualify, and only once nothing uses them: a leaf location that is genuinely finished
   * with should be archived instead, and a location still used by a service must keep appearing in
   * the list so it can be found and maintained.
   */
  fun canBeHiddenFromList() = !isLeafLevel() && services.isEmpty() && !isHiddenFromList()

  /**
   * Whether this location may have a property designation put back on it (see
   * NonResidentialService.createPropertyLocation). Removing a property location only drops its PROPERTY
   * usage - the location itself lives on - so a user who removes one and then adds it again by the same
   * name should get the original location back rather than a name clash.
   *
   * Deliberately narrow: only something that looks like a property location whose designation was removed
   * qualifies - a BOX with no usages and no services left on it. That keeps an unrelated location which
   * merely shares the name (a visit room, or a store a service still owns) from being quietly turned into
   * property storage. Archived locations are excluded: they are genuinely finished with, and unarchiving is
   * the deliberate route back.
   */
  fun canBeReinstatedAsPropertyLocation() = locationType == LocationType.BOX &&
    toUsageTypes().isEmpty() &&
    services.isEmpty() &&
    !isArchived()

  /**
   * Removes this location from the list shown in the non-residential locations UI.
   *
   * This is not a deactivation and must not be confused with one. Nothing about the location
   * changes beyond the flag: its status is untouched, its children carry on exactly as before, and
   * every service-facing endpoint keeps behaving the same way. Parent locations accumulate as
   * services are migrated off them onto their children, and this lets a user finally put one out of
   * sight once it has no services left.
   */
  fun hideFromList(
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ) {
    val amendedDate = LocalDateTime.now(clock)
    addHistory(
      attributeName = LocationAttribute.HIDDEN_FROM_LIST,
      oldValue = isHiddenFromList().toString(),
      newValue = true.toString(),
      amendedBy = userOrSystemInContext,
      amendedDate = amendedDate,
      linkedTransaction = linkedTransaction,
    )
    this.hiddenFromList = true
    this.updatedBy = userOrSystemInContext
    this.whenUpdated = amendedDate
  }

  override fun findDeactivatedLocationInHierarchy(): Location? {
    if (isActive()) {
      return this
    }
    return null
  }

  /**
   * Add or update this location's PROPERTY usage capacity (how many property containers it can hold),
   * recording history for the usage and any capacity change. Used by the property-location management
   * endpoints; the capacity stays on the PROPERTY [NonResidentialUsage] so it still syncs to NOMIS.
   */
  fun setPropertyCapacity(
    capacity: Int,
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ) {
    val existing = nonResidentialUsages.find { it.usageType == NonResidentialUsageType.PROPERTY }
    val oldCapacity = existing?.capacity
    if (existing == null) {
      addHistory(
        LocationAttribute.USAGE,
        null,
        NonResidentialUsageType.PROPERTY.description,
        userOrSystemInContext,
        LocalDateTime.now(clock),
        linkedTransaction,
      )
    }
    addUsage(NonResidentialUsageType.PROPERTY, capacity)
    if (oldCapacity != capacity) {
      addHistory(
        LocationAttribute.NON_RESIDENTIAL_CAPACITY,
        oldCapacity?.toString(),
        capacity.toString(),
        userOrSystemInContext,
        LocalDateTime.now(clock),
        linkedTransaction,
      )
    }
    this.updatedBy = userOrSystemInContext
    this.whenUpdated = LocalDateTime.now(clock)
  }

  /**
   * Remove the PROPERTY designation from this location (drop its PROPERTY usage) so it can no longer
   * store property. Returns false if it was not a property location. Recorded in history and reflected
   * to NOMIS as a removed usage.
   */
  fun removePropertyUsage(
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ): Boolean {
    val existing = nonResidentialUsages.find { it.usageType == NonResidentialUsageType.PROPERTY } ?: return false
    existing.capacity?.let { capacity ->
      addHistory(
        LocationAttribute.NON_RESIDENTIAL_CAPACITY,
        capacity.toString(),
        null,
        userOrSystemInContext,
        LocalDateTime.now(clock),
        linkedTransaction,
      )
    }
    addHistory(
      LocationAttribute.USAGE,
      NonResidentialUsageType.PROPERTY.description,
      null,
      userOrSystemInContext,
      LocalDateTime.now(clock),
      linkedTransaction,
    )
    nonResidentialUsages.remove(existing)
    this.updatedBy = userOrSystemInContext
    this.whenUpdated = LocalDateTime.now(clock)
    return true
  }

  fun addUsage(usageType: NonResidentialUsageType, capacity: Int? = null, sequence: Int = 99): NonResidentialUsage {
    val existingUsage = nonResidentialUsages.find { it.usageType == usageType }
    if (existingUsage != null) {
      existingUsage.capacity = capacity
      existingUsage.sequence = sequence
      return existingUsage
    } else {
      val nonResidentialUsage =
        NonResidentialUsage(location = this, usageType = usageType, capacity = capacity, sequence = sequence)
      nonResidentialUsages.add(nonResidentialUsage)
      return nonResidentialUsage
    }
  }

  fun addService(serviceType: ServiceType): ServiceUsage {
    val existingService = services.find { it.serviceType == serviceType }
    if (existingService == null) {
      val serviceUsage = ServiceUsage(location = this, serviceType = serviceType)
      services.add(serviceUsage)
      return serviceUsage
    }
    return existingService
  }

  fun toNonResidentialDto(): NonResidentialLocationDTO {
    val deactivatedLocation = findDeactivatedLocationInHierarchy()

    val serviceTypes = services.map { it.serviceType }.filter { serviceType ->
      fun isEditableHere(): Boolean = isLeafLevel() || serviceType.serviceFamily.editableInParent

      isEditableHere()
    }

    return NonResidentialLocationDTO(
      id = id!!,
      localName = localName?.let { formatLocation(it) } ?: getPathHierarchy(),
      code = getLocationCode(),
      status = getDerivedStatus(),
      locationType = locationType,
      pathHierarchy = getPathHierarchy(),
      isLeafLevel = isLeafLevel(),
      prisonId = prisonId,
      parentId = getParent()?.id,
      locationHierarchy = getHierarchy().map { it.copy(localName = it.localName?.let(::formatLocation)) },
      level = getLevel(),
      permanentlyInactive = isPermanentlyDeactivated(),
      deactivatedDate = deactivatedLocation?.deactivatedDate,
      deactivatedReason = deactivatedLocation?.deactivatedReason,
      deactivationReasonDescription = deactivatedLocation?.deactivationReasonDescription,
      deactivatedBy = deactivatedBy,
      usedByGroupedServices = serviceTypes.map { it.serviceFamily }.distinct().sortedBy { it.sequence },
      usedByServices = serviceTypes.sortedBy { it.sequence },
      hiddenFromList = isHiddenFromList(),
      canBeHiddenFromList = canBeHiddenFromList(),
    )
  }

  override fun toDto(
    includeChildren: Boolean,
    includeParent: Boolean,
    includeHistory: Boolean,
    countInactiveCells: Boolean,
    includeNonResidential: Boolean,
    useHistoryForUpdate: Boolean,
    countCells: Boolean,
    formatLocalName: Boolean,
    cellCertificateLocation: CellCertificateLocation?,
  ): LocationDto = super.toDto(
    includeChildren = includeChildren,
    includeParent = includeParent,
    includeHistory = includeHistory,
    countInactiveCells = countInactiveCells,
    includeNonResidential = includeNonResidential,
    useHistoryForUpdate = useHistoryForUpdate,
    countCells = countCells,
    formatLocalName = formatLocalName,
    cellCertificateLocation = cellCertificateLocation,
  ).copy(
    usage = nonResidentialUsages.map { it.toDto() }.sortedBy { it.usageType.sequence },
    servicesUsingLocation = services.map { it.toDto() }.sortedBy { it.serviceType.sequence },
    internalMovementAllowed = internalMovementAllowed,
  )

  override fun toLegacyDto(includeHistory: Boolean): LegacyLocation = super.toLegacyDto(includeHistory = includeHistory).copy(
    usage = nonResidentialUsages.map { it.toDto() },
    internalMovementAllowed = internalMovementAllowed,
  )

  override fun update(
    upsert: PatchLocationRequest,
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
    approvalRequired: Boolean,
  ): NonResidentialLocation {
    super.update(upsert, userOrSystemInContext, clock, linkedTransaction, approvalRequired)

    if (upsert is PatchNonResidentialLocationRequest) {
      upsert.servicesUsingLocation?.let {
        updateServices(it, userOrSystemInContext, clock, linkedTransaction)
        if (isLeafLevel()) {
          updateUsage(
            buildNonResidentialUsageFromService(upsert.toUsages()),
            userOrSystemInContext,
            clock,
            linkedTransaction,
          )
        }
        // only when a service maps to a type - otherwise keep the type NOMIS holds for this location
        identifyNonResidentialLocationType(it)?.let { mappedType ->
          locationType = mappedType.baseType
        }
      }
      val internalMovementAllowedUpdate = services.find { it.serviceType == ServiceType.INTERNAL_MOVEMENTS } != null
      if (internalMovementAllowed != internalMovementAllowedUpdate) {
        addHistory(
          attributeName = LocationAttribute.INTERNAL_MOVEMENT_ALLOWED,
          oldValue = this.internalMovementAllowed.toString(),
          newValue = internalMovementAllowedUpdate.toString(),
          amendedBy = userOrSystemInContext,
          amendedDate = LocalDateTime.now(clock),
          linkedTransaction = linkedTransaction,
        )
        this.internalMovementAllowed = internalMovementAllowedUpdate
      }

      if (upsert.locationType != null) {
        addHistory(
          LocationAttribute.LOCATION_TYPE,
          getDerivedLocationType().description,
          upsert.locationType.baseType.description,
          userOrSystemInContext,
          LocalDateTime.now(clock),
          linkedTransaction,
        )
        this.locationType = upsert.locationType.baseType
      }
    }

    return this
  }

  private fun buildNonResidentialUsageFromService(derivedUsages: Set<NonResidentialUsageType>): Set<NonResidentialUsageDto> {
    val newSetOfUsages = mutableSetOf<NonResidentialUsageDto>()

    val newUsages = derivedUsages.filter { it !in this.toUsageTypes() }
    newSetOfUsages.addAll(newUsages.map { NonResidentialUsageDto(it, 99) })

    val existingUsages = this.nonResidentialUsages.filter { it.usageType in derivedUsages }
    newSetOfUsages.addAll(existingUsages.map { NonResidentialUsageDto(it.usageType, it.capacity, it.sequence) })

    // These are things like PROPERTY and OTHER - we don't want to lose them if they aren't mapped to a service
    val unmappedUsages = this.nonResidentialUsages.filter { it.usageType !in ServiceType.entries.mapNotNull { st -> st.nonResidentialUsageType } }
    newSetOfUsages.addAll(unmappedUsages.map { NonResidentialUsageDto(it.usageType, it.capacity, it.sequence) })

    return newSetOfUsages.toSet()
  }

  override fun sync(upsert: NomisSyncLocationRequest, clock: Clock, linkedTransaction: LinkedTransaction): NonResidentialLocation {
    val oldLocationType = this.locationType
    super.sync(upsert, clock, linkedTransaction)
    upsert.usage?.let { usages ->
      updateUsage(usages, upsert.lastUpdatedBy, clock, linkedTransaction)
    }

    val serviceTypeForLocation = mutableSetOf<ServiceType>()
    upsert.toServiceTypes()?.let { serviceTypeForLocation.addAll(it) }
    serviceTypeForLocation.addAll(upsert.locationType.toMappedServiceTypes())

    // if the oldLocationType is different to the upsert locationType, and it was a type that had a service type mapped then check if it needs to be removed.
    // Only services derived solely from the location type are dropped - one that also has a usage type (e.g. HEARING_LOCATION)
    // is still evidenced by the usage NOMIS sent, so it is kept.
    if (oldLocationType != upsert.locationType && oldLocationType.toMappedServiceTypes().isNotEmpty()) {
      serviceTypeForLocation.removeAll { serviceType ->
        serviceType.nonResidentialUsageType == null &&
          serviceType.nonResidentialLocationType?.baseType?.let { mappedLocationType ->
            mappedLocationType != upsert.locationType
          } ?: false
      }
    }

    // Preserve DPS-only cross-cutting services NOMIS does not manage (e.g. VIDEO_ENABLED)
    serviceTypeForLocation.addAll(services.map { it.serviceType }.filter { it.crossCutting })

    updateServices(serviceTypeForLocation, upsert.lastUpdatedBy, clock, linkedTransaction)

    upsert.internalMovementAllowed?.let { internalMovementAllowedUpdate ->
      addHistory(
        attributeName = LocationAttribute.INTERNAL_MOVEMENT_ALLOWED,
        oldValue = this.internalMovementAllowed.toString(),
        newValue = internalMovementAllowedUpdate.toString(),
        amendedBy = upsert.lastUpdatedBy,
        amendedDate = LocalDateTime.now(clock),
        linkedTransaction = linkedTransaction,
      )

      this.internalMovementAllowed = internalMovementAllowedUpdate
    }
    return this
  }

  fun updateUsage(
    usage: Set<NonResidentialUsageDto>,
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ) {
    recordHistoryOfUsages(usage, userOrSystemInContext, clock, linkedTransaction)
    nonResidentialUsages.retainAll(usage.map { addUsage(it.usageType, it.capacity, it.sequence) }.toSet())
  }

  fun updateServices(
    serviceTypes: Set<ServiceType>,
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ) {
    recordHistoryOfServices(serviceTypes, userOrSystemInContext, clock, linkedTransaction)
    services.retainAll(serviceTypes.map { service -> addService(service) }.toSet())
  }

  private fun recordHistoryOfUsages(
    usage: Set<NonResidentialUsageDto>,
    updatedBy: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ) {
    val oldUsages = this.nonResidentialUsages.map { it.usageType }.toSet()
    val newUsages = usage.map { it.usageType }.toSet()

    newUsages.subtract(oldUsages).forEach { newAttribute ->
      addHistory(LocationAttribute.USAGE, null, newAttribute.description, updatedBy, LocalDateTime.now(clock), linkedTransaction)
      usage.find { it.usageType == newAttribute }?.capacity?.let { capacity ->
        addHistory(LocationAttribute.NON_RESIDENTIAL_CAPACITY, null, capacity.toString(), updatedBy, LocalDateTime.now(clock), linkedTransaction)
      }
    }

    oldUsages.subtract(newUsages).forEach { removedAttribute ->
      addHistory(LocationAttribute.USAGE, removedAttribute.description, null, updatedBy, LocalDateTime.now(clock), linkedTransaction)
    }

    newUsages.intersect(oldUsages).forEach { existingType ->
      val newUsage = usage.find { it.usageType == existingType }
      val oldUsage = this.nonResidentialUsages.find { it.usageType == existingType }
      if (newUsage != null && oldUsage != null && newUsage.capacity != oldUsage.capacity) {
        addHistory(
          LocationAttribute.NON_RESIDENTIAL_CAPACITY,
          oldUsage.capacity.toString(),
          newUsage.capacity.toString(),
          updatedBy,
          LocalDateTime.now(clock),
          linkedTransaction,
        )
      }
    }
    this.nonResidentialUsages
  }

  private fun recordHistoryOfServices(
    newServices: Set<ServiceType>,
    updatedBy: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ) {
    val oldServices = this.services.map { it.serviceType }.toSet()

    newServices.subtract(oldServices).forEach { newAttribute ->
      addHistory(LocationAttribute.USED_BY_SERVICE, null, newAttribute.description, updatedBy, LocalDateTime.now(clock), linkedTransaction)
    }

    oldServices.subtract(newServices).forEach { removedAttribute ->
      addHistory(LocationAttribute.USED_BY_SERVICE, removedAttribute.description, null, updatedBy, LocalDateTime.now(clock), linkedTransaction)
    }

    this.services
  }
}

val DEFAULT_NON_RESIDENTIAL_LOCATION_TYPE = NonResidentialLocationType.LOCATION

/**
 * The location type implied by the services using a location, or null when none of them map to one.
 * Callers updating an existing location must leave its type alone when this is null, otherwise a type
 * NOMIS owns (e.g. VISI, CLAS, ADJU) would be flattened to the default on every edit.
 */
fun identifyNonResidentialLocationType(serviceTypes: Set<ServiceType>): NonResidentialLocationType? = serviceTypes
  .sortedBy { it.locationTypePrecedence }
  .firstNotNullOfOrNull(ServiceType::nonResidentialLocationType)
