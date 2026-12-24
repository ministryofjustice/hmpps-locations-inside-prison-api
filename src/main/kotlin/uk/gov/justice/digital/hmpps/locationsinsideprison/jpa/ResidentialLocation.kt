package uk.gov.justice.digital.hmpps.locationsinsideprison.jpa

import jakarta.persistence.CascadeType
import jakarta.persistence.DiscriminatorValue
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.NamedAttributeNode
import jakarta.persistence.NamedEntityGraph
import jakarta.persistence.NamedEntityGraphs
import jakarta.persistence.OneToMany
import jakarta.persistence.OneToOne
import org.hibernate.annotations.SortNatural
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.InactiveStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LegacyLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.NomisSyncLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PatchLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PatchResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PendingChangeDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.ResidentialStructuralType
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.capitalizeWords
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.ApprovalRequestStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.ApprovalType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.CellCertificateUploadApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.CertificationApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.CertificationApprovalRequestLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.DeactivationApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.DraftChangeApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.LocationCertificationApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.PermanentDeactivationApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.UnArchiveApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ApprovalRequiredAboveThisLevelException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.CapacityException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ErrorCode
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationDoesNotRequireApprovalException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.PendingApprovalAlreadyExistsException
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.Prisoner
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.ResidentialPrisonerLocation
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.*
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.Capacity as CapacityDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.Location as LocationDto

@NamedEntityGraphs(
  value = [
    NamedEntityGraph(
      name = "residential.location.graph",
      attributeNodes = [
        NamedAttributeNode("parent"),
        NamedAttributeNode("childLocations"),
        NamedAttributeNode("capacity"),
        NamedAttributeNode("approvalRequests"),
      ],
    ),
  ],
)
@Entity
@DiscriminatorValue("RESIDENTIAL")
open class ResidentialLocation(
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

  @Enumerated(EnumType.STRING)
  open var residentialHousingType: ResidentialHousingType = ResidentialHousingType.NORMAL_ACCOMMODATION,

  @OneToOne(fetch = FetchType.LAZY, cascade = [CascadeType.ALL], optional = true, orphanRemoval = true)
  open var capacity: Capacity? = null,

  private var residentialStructure: String? = null,

  @OneToMany(mappedBy = "location", fetch = FetchType.LAZY, cascade = [CascadeType.ALL], orphanRemoval = true)
  @SortNatural
  open var approvalRequests: SortedSet<LocationCertificationApprovalRequest> = sortedSetOf(),

) : Location(
  id = id,
  code = code,
  pathHierarchy = pathHierarchy,
  locationType = locationType,
  prisonId = prisonId,
  status = status,
  parent = parent,
  localName = localName,
  comments = comments,
  orderWithinParentLocation = orderWithinParentLocation,
  deactivatedDate = deactivatedDate,
  deactivatedReason = deactivatedReason,
  proposedReactivationDate = proposedReactivationDate,
  childLocations = childLocations,
  whenCreated = whenCreated,
  whenUpdated = whenCreated,
  updatedBy = createdBy,
) {

  override fun findDeactivatedLocationInHierarchy(): Location? {
    if (!isActive()) {
      return this
    }
    return if (!isResidentialRoomOrConvertedCell()) {
      findDeactivatedParent()
    } else {
      null
    }
  }

  override fun isLeafLevel() = super.isLeafLevel() && !isStructural() && !isArea()

  fun findTopLevelResidentialLocation(): ResidentialLocation = (getParent() as? ResidentialLocation)?.findTopLevelResidentialLocation() ?: this

  override fun isResidentialRoomOrConvertedCell() = isNonResType() || isConvertedCell()

  override fun hasDeactivatedParent() = !isResidentialRoomOrConvertedCell() && findDeactivatedParent() != null

  fun isNonResType() = locationType in ResidentialLocationType.entries.filter { it.nonResType }.map { it.baseType }
  fun isLocationShownOnResidentialSummary() = locationType in ResidentialLocationType.entries.filter { it.display }.map { it.baseType }

  fun getCurrentlyHeldWorkingCapacity(): Int? = capacity?.workingCapacity

  fun getWorkingCapacityIgnoreParent(): Int = cellLocations().filter { it.isActive() && it.countsTowardsCapacity() }
    .sumOf { it.getCurrentlyHeldWorkingCapacity() ?: 0 }

  fun getWorkingCapacityIgnoringInactiveStatus(): Int = cellLocations().filter { isCurrentCellOrNotPermanentlyInactive(it) && it.countsTowardsCapacity() }
    .sumOf { it.getCurrentlyHeldWorkingCapacity() ?: 0 }

  fun calcOldWorkingCapacity() = cellLocations().filter { isCurrentCellOrNotPermanentlyInactive(it) && (!it.isDraft()) && it.countsTowardsCapacity() }
    .sumOf { it.getOldWorkingCapacity() ?: 0 }

  fun calcWorkingCapacity(includePendingOrDraft: Boolean = false) = cellLocations().filter { isCurrentCellOrNotPermanentlyInactive(it) && (!it.isDraft() || includePendingOrDraft) && it.countsTowardsCapacity() }
    .sumOf { it.getWorkingCapacity(includePendingOrDraft) ?: 0 }

  fun calcWorkingCapacityForCertificate(): Int = cellLocations().filter { isCurrentCellOrNotPermanentlyInactive(it) && !it.isDraft() && it.countsTowardsCapacity() }
    .sumOf { it.getWorkingCapacityForCertificate() ?: 0 }

  fun calcMaxCapacity(includePendingOrDraft: Boolean = false): Int = cellLocations().filter { isCurrentCellOrNotPermanentlyInactive(it) && (!it.isDraft() || includePendingOrDraft) && it.countsTowardsCapacity() }
    .sumOf { it.getMaxCapacity(includePendingOrDraft) ?: 0 }

  fun calcCertifiedNormalAccommodation(includePendingOrDraft: Boolean = false): Int = cellLocations().filter { isCurrentCellOrNotPermanentlyInactive(it) && (!it.isDraft() || includePendingOrDraft) && it.countsTowardsCapacity() }
    .sumOf { it.getCertifiedNormalAccommodation(includePendingOrDraft) ?: 0 }

  private fun hasCertifiedCells(): Boolean = cellLocations().filter { isCurrentCellOrNotPermanentlyInactive(it) }
    .any { it.isCertified() }

  override fun hasPendingCertificationApproval() = getPendingApprovalRequest() != null

  private fun hasPendingChangesBelowThisLevel() = childLocations.filterIsInstance<Cell>().any { it.hasPendingCertificationApproval() || it.isDraft() }

  /**
   * Returns every PENDING approval request attached to a location anywhere below this one (recursively).
   * Each returned request exposes its own `location` (where the change is pending) and that location's parent.
   * Intended to guard changes (e.g. archiving) made at a level above an in-flight pending approval.
   */
  fun findPendingApprovalRequestsBelowThisLevel(): List<LocationCertificationApprovalRequest> = findSubLocations()
    .filterIsInstance<ResidentialLocation>()
    .flatMap { location -> location.approvalRequests.filter { it.isPending() } }

  fun getPendingApprovalRequest(): LocationCertificationApprovalRequest? = findHighestLevelPending()?.approvalRequests?.firstOrNull { it.isPending() }

  fun getLatestApprovedDeactivationRequest(): LocationCertificationApprovalRequest? = findHighestLevelForStatus(
    ApprovalRequestStatus.APPROVED,
  )?.approvalRequests?.firstOrNull { it.isApproved() && it.getApprovalType() == ApprovalType.DEACTIVATION }

  protected fun findHighestLevelPending(includeDrafts: Boolean = false) = findHighestLevelForStatus(includeDrafts = includeDrafts)

  protected fun findHighestLevelForStatus(
    approvalStatus: ApprovalRequestStatus = ApprovalRequestStatus.PENDING,
    includeDrafts: Boolean = false,
  ): ResidentialLocation? {
    var current: ResidentialLocation? = this
    var highestPending: ResidentialLocation? = null

    while (current != null) {
      if ((includeDrafts && current.isDraft()) || current.approvalRequests.firstOrNull { it.status == approvalStatus } != null) {
        highestPending = current
      }
      current = current.getParent() as? ResidentialLocation
    }

    return highestPending
  }

  fun setStructure(wingStructure: List<ResidentialStructuralType>) {
    this.residentialStructure = wingStructure.joinToString(separator = ",") { it.name }
  }

  fun getStructure(): List<ResidentialStructuralType>? = this.residentialStructure?.split(",")?.map { ResidentialStructuralType.valueOf(it.trim()) }

  fun getNextLevelTypeWithinStructure() = findTopLevelResidentialLocation().getStructure()?.let { structure ->
    val pos = structure.indexOfFirst { it.locationType == locationType } + 1
    if (pos < structure.size) structure[pos] else ResidentialStructuralType.valueOf(locationType.name).defaultNextLevel
  }

  fun getDefaultNextLevel() = getResidentialStructuralType()?.defaultNextLevel

  fun getResidentialStructuralType() = ResidentialStructuralType.entries.firstOrNull { it.locationType == locationType }

  fun requestApprovalForDraftLocation(
    requestedDate: LocalDateTime,
    requestedBy: String,
  ): DraftChangeApprovalRequest {
    val topLevelPendingLocation = findHighestLevelPending(includeDrafts = true)
    if (topLevelPendingLocation != null && this != topLevelPendingLocation) {
      throw ApprovalRequiredAboveThisLevelException(this.getKey(), topLevelPendingLocation.getKey())
    }

    if (hasPendingCertificationApproval()) {
      throw PendingApprovalAlreadyExistsException(getKey())
    }

    if (!isDraft()) {
      throw LocationDoesNotRequireApprovalException(getKey())
    }

    // When the draft sits below the top-level wing and certifying it changes the set of accommodation types held by
    // the wing, surface the resulting (post-change) top-level accommodation types / used-for so the UI can warn that
    // levels above are affected. A brand-new draft wing (this == topLevel) has no level above, so nothing is captured.
    val topLevel = findTopLevelResidentialLocation()
    val affectsLevelsAbove = this != topLevel &&
      topLevel.getAccommodationTypes(includeDraftCells = false) != topLevel.getAccommodationTypes(includeDraftCells = true)

    return addApprovalToLocation(
      DraftChangeApprovalRequest(
        location = this,
        requestedBy = requestedBy,
        requestedDate = requestedDate,
        maxCapacityChange = calcMaxCapacity(true) - calcMaxCapacity(),
        workingCapacityChange = calcWorkingCapacity(true) - calcWorkingCapacity(),
        certifiedNormalAccommodationChange = calcCertifiedNormalAccommodation(true) - calcCertifiedNormalAccommodation(),
        topLevelAccommodationTypes = if (affectsLevelsAbove) topLevel.getAccommodationTypes(includeDraftCells = true).toCsvOrNull() else null,
        topLevelUsedFor = if (affectsLevelsAbove) topLevel.getUsedForTypes(includeDraftCells = true).toCsvOrNull() else null,
      ),
    ) as DraftChangeApprovalRequest
  }

  fun requestApprovalForDeactivation(
    requestedDate: LocalDateTime,
    requestedBy: String,
    workingCapacityChange: Int,
    reasonForChange: String,
    deactivatedReason: DeactivatedReason,
    deactivationReasonDescription: String? = null,
    proposedReactivationDate: LocalDate? = null,
    planetFmReference: String? = null,
  ): LocationCertificationApprovalRequest {
    if (hasPendingCertificationApproval()) {
      throw PendingApprovalAlreadyExistsException(getKey())
    }

    return addApprovalToLocation(
      DeactivationApprovalRequest(
        location = this,
        requestedBy = requestedBy,
        requestedDate = requestedDate,
        reasonForChange = reasonForChange,
        workingCapacityChange = workingCapacityChange,
        deactivatedReason = deactivatedReason,
        deactivationReasonDescription = deactivationReasonDescription,
        proposedReactivationDate = proposedReactivationDate,
        planetFmReference = planetFmReference,
      ),
    ) as DeactivationApprovalRequest
  }

  fun requestApprovalForPermanentDeactivation(
    requestedDate: LocalDateTime,
    requestedBy: String,
    workingCapacityChange: Int,
    reasonForChange: String,
  ): PermanentDeactivationApprovalRequest {
    if (hasPendingCertificationApproval()) {
      throw PendingApprovalAlreadyExistsException(getKey())
    }

    return addApprovalToLocation(
      PermanentDeactivationApprovalRequest(
        location = this,
        requestedBy = requestedBy,
        requestedDate = requestedDate,
        reasonForChange = reasonForChange,
        workingCapacityChange = workingCapacityChange,
      ),
    ) as PermanentDeactivationApprovalRequest
  }

  fun requestApprovalForUnArchive(
    requestedDate: LocalDateTime,
    requestedBy: String,
    reasonForChange: String? = null,
  ): UnArchiveApprovalRequest {
    if (hasPendingCertificationApproval()) {
      throw PendingApprovalAlreadyExistsException(getKey())
    }

    return addApprovalToLocation(
      UnArchiveApprovalRequest(
        location = this,
        requestedBy = requestedBy,
        requestedDate = requestedDate,
        reasonForChange = reasonForChange,
      ),
    ) as UnArchiveApprovalRequest
  }

  open fun processApproval(
    pendingApprovalRequest: CertificationApprovalRequest,
    approvedBy: String,
    approvedDate: LocalDateTime,
    linkedTransaction: LinkedTransaction,
    clock: Clock,
  ) {
    getResidentialLocationsBelowThisLevel().forEach {
      it.processApproval(
        pendingApprovalRequest = pendingApprovalRequest,
        approvedDate = approvedDate,
        approvedBy = approvedBy,
        linkedTransaction = linkedTransaction,
        clock = clock,
      )
    }
  }

  protected fun finishApproval(
    pendingApprovalRequest: CertificationApprovalRequest,
    approvedBy: String,
    approvedDate: LocalDateTime,
    linkedTransaction: LinkedTransaction,
  ) {
    when (pendingApprovalRequest) {
      is DraftChangeApprovalRequest -> {
        temporarilyDeactivate(
          deactivatedReason = DeactivatedReason.NEW_BUILD,
          deactivatedDate = approvedDate,
          linkedTransaction = linkedTransaction,
          userOrSystemInContext = approvedBy,
          shortTermDeactivation = true,
        )
      }
    }
  }

  fun addApprovalToLocation(approvalRequest: LocationCertificationApprovalRequest): LocationCertificationApprovalRequest {
    approvalRequests.add(approvalRequest)
    approvalRequest.locations = sortedSetOf(approvalRequest.generateLocationHierarchy())
    return approvalRequest
  }

  fun approve(
    pendingApprovalRequest: CertificationApprovalRequest,
    approvedBy: String,
    approvedDate: LocalDateTime,
    linkedTransaction: LinkedTransaction,
    clock: Clock,
  ) {
    processApproval(
      pendingApprovalRequest = pendingApprovalRequest,
      approvedDate = approvedDate,
      approvedBy = approvedBy,
      linkedTransaction = linkedTransaction,
      clock = clock,
    )
    finishApproval(
      pendingApprovalRequest = pendingApprovalRequest,
      approvedBy = approvedBy,
      approvedDate = approvedDate,
      linkedTransaction = linkedTransaction,
    )
  }

  private fun getAttributes(): Set<ResidentialAttribute> = cellLocations().filter { isCurrentCellOrNotPermanentlyInactive(it) }
    .flatMap { it.attributes }
    .toSet()

  fun getAccommodationTypes(): Set<AccommodationType> = cellLocations().filter { isCurrentCellOrNotPermanentlyInactive(it) }
    .map { it.accommodationType }
    .toSet()

  // Variants that can exclude draft cells, used when working out whether a pending change alters the set of
  // accommodation types / used-for held above the location being approved (the no-arg getAccommodationTypes()
  // already includes draft cells, so includeDraftCells = true matches its behaviour).
  fun getAccommodationTypes(includeDraftCells: Boolean): Set<AccommodationType> = cellLocations()
    .filter { isCurrentCellOrNotPermanentlyInactive(it) && (includeDraftCells || !it.isDraft()) }
    .map { it.accommodationType }
    .toSet()

  fun getUsedForTypes(includeDraftCells: Boolean): Set<UsedForType> = cellLocations()
    .filter { isCurrentCellOrNotPermanentlyInactive(it) && (includeDraftCells || !it.isDraft()) }
    .flatMap { it.usedFor }
    .map { it.usedFor }
    .toSet()

  open fun getUsedForValues(): MutableSet<CellUsedFor> = cellLocations().filter { isCurrentCellOrNotPermanentlyInactive(it) }
    .flatMap { it.usedFor }
    .toMutableSet()

  private fun getSpecialistCellTypes(): Set<SpecialistCell> = cellLocations().filter { isCurrentCellOrNotPermanentlyInactive(it) }
    .flatMap { it.specialistCellTypes }
    .toSet()

  private fun isCurrentCellOrNotPermanentlyInactive(cell: Cell) = !cell.isPermanentlyDeactivated() || cell == this

  private fun getInactiveCellCount() = cellLocations().count { it.isTemporarilyDeactivated() }

  fun updateCellUsedFor(
    newUsedFor: Set<UsedForType>,
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ): List<Cell> {
    // Used-for values are only meaningful for normal accommodation cells, so only those cells have their
    // data changed. Parent (wing/landing) locations still record history as before. Returns the cells
    // actually updated so the caller can keep any current cell certificate in sync.
    val updatedCells = mutableListOf<Cell>()

    fun ResidentialLocation.applyUsedForUpdate() {
      if (this is Cell) {
        if (accommodationType == AccommodationType.NORMAL_ACCOMMODATION) {
          updateUsedFor(newUsedFor, userOrSystemInContext, clock, linkedTransaction)
          updatedCells += this
        }
      } else {
        // Parents hold no used-for data themselves - only record history, and base it on the normal
        // accommodation cells, since those are the only cells that actually change.
        recordParentUsedForHistory(newUsedFor, userOrSystemInContext, clock, linkedTransaction)
      }
    }

    if (cellLocations().isNotEmpty()) {
      applyUsedForUpdate()
    }
    findSubLocations().filterIsInstance<ResidentialLocation>().filter { it.cellLocations().isNotEmpty() }
      .forEach { it.applyUsedForUpdate() }

    return updatedCells
  }

  fun removeCell(cell: Cell): Boolean = cell.isDraft() && childLocations.remove(cell)

  open fun addUsedFor(
    usedForType: UsedForType,
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ): CellUsedFor {
    addHistory(
      LocationAttribute.USED_FOR,
      null,
      usedForType.description,
      userOrSystemInContext,
      LocalDateTime.now(clock),
      linkedTransaction,
    )
    return CellUsedFor(location = this, usedFor = usedForType)
  }

  fun updateUsedFor(
    newUsedFor: Set<UsedForType>,
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ) {
    recordRemovedUsedForTypes(getUsedForValues(), newUsedFor, userOrSystemInContext, clock, linkedTransaction)
    getUsedForValues().retainAll(
      newUsedFor.map { addUsedFor(it, userOrSystemInContext, clock, linkedTransaction) }
        .toSet(),
    )
  }

  // Records used-for history on a parent location without storing any used-for data on it. The history is
  // based on the parent's normal accommodation cells, which are the only cells a used-for update changes.
  private fun recordParentUsedForHistory(
    newUsedFor: Set<UsedForType>,
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ) {
    recordRemovedUsedForTypes(getNormalAccommodationUsedForValues(), newUsedFor, userOrSystemInContext, clock, linkedTransaction)
    newUsedFor.forEach { addUsedFor(it, userOrSystemInContext, clock, linkedTransaction) }
  }

  private fun getNormalAccommodationUsedForValues(): Set<CellUsedFor> = cellLocations()
    .filter { isCurrentCellOrNotPermanentlyInactive(it) && it.accommodationType == AccommodationType.NORMAL_ACCOMMODATION }
    .flatMap { it.usedFor }
    .toSet()

  protected fun recordRemovedUsedForTypes(
    currentUsedFor: Set<CellUsedFor>,
    newUsedFor: Set<UsedForType>,
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ) {
    val oldUsedFor = currentUsedFor.map { it.usedFor }.toSet()
    if (oldUsedFor != newUsedFor) {
      oldUsedFor.forEach { removedUsedFor ->
        addHistory(
          LocationAttribute.USED_FOR,
          removedUsedFor.description,
          null,
          userOrSystemInContext,
          LocalDateTime.now(clock),
          linkedTransaction,
        )
      }

      oldUsedFor.intersect(newUsedFor).forEach { keptUsedFor ->
        addHistory(
          LocationAttribute.USED_FOR,
          null,
          keptUsedFor.description,
          userOrSystemInContext,
          LocalDateTime.now(clock),
          linkedTransaction,
        )
      }
    }
  }

  fun updateCellSpecialistCellTypes(
    specialistCellTypes: Set<SpecialistCellType>,
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ) {
    cellLocations().forEach {
      it.updateSpecialistCellTypes(
        specialistCellTypes,
        userOrSystemInContext,
        clock,
        linkedTransaction,
      )
    }
  }

  protected fun handleNomisCapacitySync(
    upsert: NomisSyncLocationRequest,
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ) {
    upsert.capacity?.let {
      with(upsert.capacity) {
        val changeCNA = certifiedNormalAccommodation ?: capacity?.certifiedNormalAccommodation ?: 0

        addHistory(
          LocationAttribute.MAX_CAPACITY,
          capacity?.maxCapacity?.toString() ?: "None",
          maxCapacity.toString(),
          userOrSystemInContext,
          LocalDateTime.now(clock),
          linkedTransaction,
        )
        addHistory(
          LocationAttribute.WORKING_CAPACITY,
          capacity?.workingCapacity?.toString() ?: "None",
          workingCapacity.toString(),
          userOrSystemInContext,
          LocalDateTime.now(clock),
          linkedTransaction,
        )

        addHistory(
          LocationAttribute.CERTIFIED_CAPACITY,
          capacity?.certifiedNormalAccommodation?.toString() ?: "None",
          changeCNA.toString(),
          userOrSystemInContext,
          LocalDateTime.now(clock),
          linkedTransaction,
        )

        if (capacity != null) {
          capacity?.setCapacity(
            maxCapacity = maxCapacity,
            workingCapacity = workingCapacity,
            certifiedNormalAccommodation = changeCNA,
          )
        } else {
          capacity = Capacity(
            maxCapacity = maxCapacity,
            workingCapacity = workingCapacity,
            certifiedNormalAccommodation = changeCNA,
          )
        }
      }
    }
  }

  fun getInactiveStatus(): InactiveStatus? {
    if (!isTemporarilyDeactivated()) return null
    return when {
      hasPendingCertificationApproval() -> InactiveStatus.INACTIVE_PEND_CHANGE_REQ
      isShortTermInactive() -> InactiveStatus.INACTIVE_TEMP
      else -> InactiveStatus.INACTIVE_MATCHING_CELL_CERT
    }
  }

  /**
   * Whether this location is out of use without its certified working capacity having been reduced. Rooms converted
   * from cells hold no capacity, so they are ignored. Cells holding a working capacity of zero only decide the answer
   * when there is nothing else to go on: reactivating them changes no capacity, so one of them must not make a wing
   * look temporarily inactive when the rest of it needs a certificate change (MAPA-561). A location made up only of
   * converted rooms has no capacity to certify, so it is always temporarily inactive.
   */
  fun isShortTermInactive(): Boolean {
    val (convertedRooms, cells) = cellLocations().filter { !it.isDraft() }.partition { it.isConvertedCell() }
    if (cells.isEmpty()) return convertedRooms.isNotEmpty()
    return cells.filter { it.holdsWorkingCapacity() }.ifEmpty { cells }.any { it.isShortTermInactive() }
  }

  fun markAsTemporarilyOffCellCert() {
    cellLocations().filter { !it.isConvertedCell() }.forEach {
      it.markAsTemporarilyOffCellCert()
    }
  }

  fun removeTemporarilyOffCellCert() {
    cellLocations().forEach {
      it.removeTemporarilyOffCellCert()
    }
  }

  override fun sync(
    upsert: NomisSyncLocationRequest,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
  ): ResidentialLocation {
    super.sync(upsert, clock, linkedTransaction)

    addHistory(
      LocationAttribute.RESIDENTIAL_HOUSING_TYPE,
      this.residentialHousingType.description,
      upsert.residentialHousingType?.description,
      upsert.lastUpdatedBy,
      LocalDateTime.now(clock),
      linkedTransaction,
    )
    upsert.residentialHousingType?.let {
      this.residentialHousingType = it
    }

    return this
  }

  /**
   * The cells that [toCellCertificateLocation] would put on the certificate below this level - i.e. leaf
   * locations, applying the same not-draft filter. Used to work out which certifiable cells a cell
   * certificate upload did not cover, without a separate lookup for each one.
   */
  fun certifiableCells(): List<Cell> = getResidentialLocationsBelowThisLevel()
    .filter { !it.isDraft() && (it.isStructural() || it.isCell() || it.isConvertedCell()) }
    .flatMap { if (it.isStructural()) it.certifiableCells() else listOf(it as Cell) }

  /**
   * [certifiedCapacityOverrides], keyed by cell path hierarchy, supplies the certified capacity for cells
   * that came from a cell certificate upload. Ingestion no longer forces the uploaded working (or max)
   * capacity onto the location, so the certificate must record the uploaded values rather than derive
   * them from current state.
   *
   * Wings, landings and other structural locations always total the certificate rows below them, whether their own
   * row is new or copied from the current certificate. A copied total can include cells that have since been moved
   * or archived, and a total of the live capacities can differ from the certified figures of the cells listed below
   * it (MAPA-568).
   */
  fun toCellCertificateLocation(
    approvalRequest: CertificationApprovalRequest,
    currentCellCertificate: CellCertificate?,
    certifiedCapacityOverrides: Map<String, CertifiedCapacity> = emptyMap(),
  ): CellCertificateLocation {
    val subLocations: List<CellCertificateLocation> = getResidentialLocationsBelowThisLevel()
      .filter { !it.isDraft() && (it.isStructural() || it.isCell() || it.isConvertedCell()) }
      .map { it.toCellCertificateLocation(approvalRequest, currentCellCertificate, certifiedCapacityOverrides) }

    val totalOfRowsBelow = if (isStructural()) subLocations.totalCertifiedCapacity() else null

    val locationInExistingCertificate = currentCellCertificate?.findLocationInCertificate(getPathHierarchy())
    // A cell certificate upload re-certifies every location directly from current state, so always build
    // fresh rows rather than cloning the previous certificate (which would keep stale capacities).
    if (approvalRequest is CellCertificateUploadApprovalRequest || approvalLocationIsPartOfHierarchy(approvalRequest) || locationInExistingCertificate == null) {
      val certifiedCapacity = totalOfRowsBelow ?: certifiedCapacityOverrides[getPathHierarchy()]
      return CellCertificateLocation(
        locationType = getDerivedLocationType(),
        locationCode = getLocationCode(),
        pathHierarchy = getPathHierarchy(),
        localName = localName?.capitalizeWords(),
        cellMark = if (this is Cell) {
          getDoorCellMark()
        } else {
          null
        },
        level = getLevel(),
        inCellSanitation = if (this is Cell) {
          getSanitationOfCell()
        } else {
          null
        },
        maxCapacity = certifiedCapacity?.maxCapacity ?: calcMaxCapacity(),
        workingCapacity = certifiedCapacity?.workingCapacity ?: if (approvalRequest is DraftChangeApprovalRequest) {
          getWorkingCapacityIgnoringInactiveStatus()
        } else {
          calcWorkingCapacityForCertificate()
        },
        certifiedNormalAccommodation = certifiedCapacity?.certifiedNormalAccommodation ?: calcCertifiedNormalAccommodation(),
        usedForTypes = getUsedForValuesAsCSV(),
        accommodationTypes = getAccommodationTypesAsCSV(),
        specialistCellTypes = getSpecialistCellTypesAsCSV(),
        convertedCellType = if (this is Cell && isConvertedCell()) {
          convertedCellType
        } else {
          null
        },
        otherConvertedCellType = if (this is Cell && isConvertedCell()) {
          getOtherConvertedCellType()
        } else {
          null
        },
        subLocations = subLocations.toSortedSet(),
      )
    } else {
      return locationInExistingCertificate.clone(subLocations.toSortedSet(), totalOfRowsBelow)
    }
  }

  fun approvalLocationIsPartOfHierarchy(approvalRequest: CertificationApprovalRequest) = (approvalRequest as? LocationCertificationApprovalRequest)?.location?.let { location ->
    isInHierarchy(location) || findLocation(location.getKey()) != null
  } ?: false

  fun toCertificationApprovalRequestLocation(includeDraftOrPending: Boolean = false, reactivation: Boolean = false, deactivation: Boolean = false): CertificationApprovalRequestLocation {
    val subLocations: List<CertificationApprovalRequestLocation> = getResidentialLocationsBelowThisLevel()
      .filter { (it.isStructural() || it.isCell() || it.isConvertedCell()) }
      .map {
        it.toCertificationApprovalRequestLocation(
          includeDraftOrPending = includeDraftOrPending,
          reactivation = reactivation,
          deactivation = deactivation,
        )
      }

    return CertificationApprovalRequestLocation(
      locationType = locationType,
      locationCode = getLocationCode(),
      pathHierarchy = getPathHierarchy(),
      localName = localName?.capitalizeWords(),
      cellMark = if (this is Cell) {
        getDoorCellMark(includePending = includeDraftOrPending)
      } else {
        null
      },
      currentCellMark = if (this is Cell) {
        getDoorCellMark(includePending = false)
      } else {
        null
      },
      level = getLevel(),
      inCellSanitation = if (this is Cell) {
        getSanitationOfCell(includePending = includeDraftOrPending)
      } else {
        null
      },
      currentInCellSanitation = if (this is Cell) {
        getSanitationOfCell(includePending = false)
      } else {
        null
      },
      currentMaxCapacity = calcMaxCapacity(),
      maxCapacity = calcMaxCapacity(includeDraftOrPending),
      currentWorkingCapacity = calcWorkingCapacity(),
      workingCapacity = if (reactivation) {
        getWorkingCapacityIgnoringInactiveStatus()
      } else if (deactivation) {
        0
      } else {
        calcWorkingCapacity(includeDraftOrPending)
      },
      currentCertifiedNormalAccommodation = calcCertifiedNormalAccommodation(),
      certifiedNormalAccommodation = calcCertifiedNormalAccommodation(includeDraftOrPending),
      usedForTypes = getUsedForValuesAsCSV(),
      accommodationTypes = getAccommodationTypesAsCSV(),
      currentSpecialistCellTypes = getSpecialistCellTypesAsCSV(),
      specialistCellTypes = getSpecialistCellTypesAsCSV(includePending = includeDraftOrPending),
      convertedCellType = if (this is Cell && isConvertedCell()) {
        convertedCellType
      } else {
        null
      },
      subLocations = subLocations.toSortedSet(),
    )
  }

  fun getSpecialistCellTypesAsCSV(): String? = getSpecialistCellTypes().map { it.specialistCellType }.distinct().takeIf { it.isNotEmpty() }
    ?.joinToString(separator = ",") { it.name }

  fun getSpecialistCellTypesAsCSV(includePending: Boolean): String? = cellLocations()
    .filter { isCurrentCellOrNotPermanentlyInactive(it) }
    .flatMap { it.getSpecialistCellTypesForCell(includePending = includePending) }
    .distinct()
    .takeIf { it.isNotEmpty() }
    ?.joinToString(separator = ",") { it.name }

  private fun getAccommodationTypesAsCSV(): String? = getAccommodationTypes().takeIf { it.isNotEmpty() }?.joinToString(separator = ",") { it.name }

  fun getUsedForValuesAsCSV(): String? = getUsedForValues().map { it.usedFor }.distinct().takeIf { it.isNotEmpty() }
    ?.joinToString(separator = ",") { it.name }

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

    wingStructure = getStructure(),
    inactiveStatus = getInactiveStatus(),
    capacity = CapacityDto(
      maxCapacity = calcMaxCapacity(),
      workingCapacity = calcWorkingCapacity(),
      certifiedNormalAccommodation = calcCertifiedNormalAccommodation(),
    ),
    topLevelApprovalLocationId = findHighestLevelPending(includeDrafts = true)?.id,
    pendingApprovalRequestId = getPendingApprovalRequest()?.id,
    lastDeactivationReasonForChange = getLastReasonForDeactivation(),
    currentCellCertificate = cellCertificateLocation?.toDto(traverseDown = false),
    pendingChanges = if (hasPendingCertificationApproval() || hasPendingChangesBelowThisLevel() || isDraft()) {
      PendingChangeDto(
        maxCapacity = calcMaxCapacity(true),
        workingCapacity = calcWorkingCapacity(true),
        certifiedNormalAccommodation = calcCertifiedNormalAccommodation(true),
      )
    } else {
      null
    },

    certifiedCell = hasCertifiedCells(),

    accommodationTypes = getAccommodationTypes().map { it }.distinct().sortedBy { it.sequence },
    usedFor = getUsedForValues().map { it.usedFor }.distinct().sortedBy { it.sequence },

    specialistCellTypes = getSpecialistCellTypes().map { it.specialistCellType }.distinct().sortedBy { it.sequence },
    inactiveCells = if (countInactiveCells) {
      getInactiveCellCount()
    } else {
      null
    },
    numberOfCellLocations = if (countCells) {
      countCellAndNonResLocations()
    } else {
      null
    },
  )

  private fun getLastReasonForDeactivation(): String? {
    val pendingApprovalRequest = getPendingApprovalRequest()
    return if (ApprovalType.DEACTIVATION == pendingApprovalRequest?.getApprovalType()) {
      pendingApprovalRequest.reasonForChange
    } else if (getInactiveStatus() == InactiveStatus.INACTIVE_MATCHING_CELL_CERT) {
      // Only surface the explanation when the current deactivation is aligned to the cell certificate.
      // A short-term temporary deactivation requires no explanation, so any previously approved
      // deactivation reason must not be resurfaced on the temp-inactive banner (MAPA-133).
      getLatestApprovedDeactivationRequest()?.reasonForChange
    } else {
      null
    }
  }

  override fun toLegacyDto(includeHistory: Boolean): LegacyLocation = super.toLegacyDto(includeHistory = includeHistory).copy(
    residentialHousingType = residentialHousingType,

    ignoreWorkingCapacity = true,

    capacity = CapacityDto(
      maxCapacity = calcMaxCapacity(),
      workingCapacity = calcWorkingCapacity(),
      certifiedNormalAccommodation = calcCertifiedNormalAccommodation(),
    ),
    certifiedCell = hasCertifiedCells(),
    attributes = getAttributes().map { it.attributeValue }.distinct().sortedBy { it.name },
  )

  override fun update(
    upsert: PatchLocationRequest,
    userOrSystemInContext: String,
    clock: Clock,
    linkedTransaction: LinkedTransaction,
    approvalRequired: Boolean,
  ): ResidentialLocation {
    super.update(upsert, userOrSystemInContext, clock, linkedTransaction, approvalRequired)

    if (upsert is PatchResidentialLocationRequest) {
      upsert.locationType?.let {
        // Record the history before changing the type: recording it after would give the same old and new value,
        // and addHistory drops a change that changes nothing (MAPA-548)
        addHistory(
          LocationAttribute.LOCATION_TYPE,
          this.locationType.description,
          it.baseType.description,
          userOrSystemInContext,
          LocalDateTime.now(clock),
          linkedTransaction,
        )
        this.locationType = it.baseType
      }
    }

    return this
  }

  override fun toResidentialPrisonerLocation(mapOfPrisoners: Map<String, List<Prisoner>>): ResidentialPrisonerLocation = super.toResidentialPrisonerLocation(mapOfPrisoners).copy(
    capacity = CapacityDto(
      maxCapacity = calcMaxCapacity(),
      workingCapacity = calcWorkingCapacity(),
      certifiedNormalAccommodation = calcCertifiedNormalAccommodation(),
    ),
    certified = hasCertifiedCells(),
  )

  open fun setCapacity(
    maxCapacity: Int = 0,
    workingCapacity: Int = 0,
    certifiedNormalAccommodation: Int = 0,
    userOrSystemInContext: String,
    amendedDate: LocalDateTime,
    linkedTransaction: LinkedTransaction,
  ) {
    if (isCell() || isVirtualResidentialLocation()) {
      if (maxCapacity != (capacity?.maxCapacity ?: 0) ||
        certifiedNormalAccommodation != (capacity?.certifiedNormalAccommodation ?: 0) ||
        workingCapacity != (getCurrentlyHeldWorkingCapacity() ?: 0)
      ) {
        log.info("${getKey()}: Updating max capacity from ${capacity?.maxCapacity ?: 0} to $maxCapacity, CNA from ${capacity?.certifiedNormalAccommodation ?: 0} to $certifiedNormalAccommodation and working capacity from ${getCurrentlyHeldWorkingCapacity() ?: 0} to $workingCapacity")

        addHistory(
          LocationAttribute.MAX_CAPACITY,
          capacity?.maxCapacity?.toString() ?: "None",
          maxCapacity.toString(),
          userOrSystemInContext,
          amendedDate,
          linkedTransaction,
        )
        addHistory(
          LocationAttribute.WORKING_CAPACITY,
          getCurrentlyHeldWorkingCapacity()?.let { getCurrentlyHeldWorkingCapacity().toString() } ?: "None",
          workingCapacity.toString(),
          userOrSystemInContext,
          amendedDate,
          linkedTransaction,
        )
        addHistory(
          LocationAttribute.CERTIFIED_CAPACITY,
          // The cell's own stored CNA, not calcCertifiedNormalAccommodation(): that aggregates over
          // cellLocations(), which excludes a cell once it is permanently deactivated, so an archive would record
          // an old value of zero and leave a later unarchive nothing to restore from (MAPA-391).
          capacity?.certifiedNormalAccommodation?.toString() ?: "None",
          certifiedNormalAccommodation.toString(),
          userOrSystemInContext,
          amendedDate,
          linkedTransaction,
        )

        if (capacity != null) {
          capacity?.setCapacity(maxCapacity, workingCapacity, certifiedNormalAccommodation)
        } else {
          capacity = Capacity(
            maxCapacity = maxCapacity,
            workingCapacity = workingCapacity,
            certifiedNormalAccommodation = certifiedNormalAccommodation,
          )
        }

        this.updatedBy = userOrSystemInContext
        this.whenUpdated = amendedDate
      }
    } else {
      log.warn("Capacity cannot be set on ${getKey()}, not a cell or virtual location")
    }
  }
}

/** The highest max capacity a cell can have. */
const val MAX_CELL_CAPACITY = 99

/**
 * The highest max capacity a virtual location (RECP, COURT, TAP or CSWAP) can have. These hold everyone who is, for
 * example, out on temporary absence at the same time, which at an open prison can be more than [MAX_CELL_CAPACITY].
 */
const val MAX_VIRTUAL_LOCATION_CAPACITY = 999

fun validateCapacity(
  locationKey: String,
  certifiedNormalAccommodation: Int,
  workingCapacity: Int,
  maxCapacity: Int,
  accommodationType: AccommodationType = AccommodationType.NORMAL_ACCOMMODATION,
  specialistCellTypes: Set<SpecialistCellType> = emptySet(),
  permanentlyDeactivated: Boolean = false,
  temporarilyDeactivated: Boolean = false,
  virtualLocation: Boolean = false,
) {
  if (workingCapacity > 99) {
    throw CapacityException(
      locationKey,
      "Working capacity must be less than 100",
      ErrorCode.WorkingCapacityLimitExceeded,
    )
  }
  val maxCapacityLimit = if (virtualLocation) MAX_VIRTUAL_LOCATION_CAPACITY else MAX_CELL_CAPACITY
  if (maxCapacity > maxCapacityLimit) {
    throw CapacityException(locationKey, "Max capacity must be less than ${maxCapacityLimit + 1}", ErrorCode.MaxCapacityLimitExceeded)
  }
  if (workingCapacity > maxCapacity) {
    throw CapacityException(
      locationKey,
      "Working capacity ($workingCapacity) cannot be more than max capacity ($maxCapacity)",
      ErrorCode.WorkingCapacityExceedsMaxCapacity,
    )
  }
  if (maxCapacity == 0 && !permanentlyDeactivated) {
    throw CapacityException(locationKey, "Max capacity cannot be zero", ErrorCode.MaxCapacityCannotBeZero)
  }

  if (!(permanentlyDeactivated || temporarilyDeactivated || virtualLocation)) {
    if (!isCapacityValid(
        workingCapacity,
        certifiedNormalAccommodation,
        accommodationType = accommodationType,
        specialistCellTypes = specialistCellTypes,
      )
    ) {
      throw CapacityException(
        locationKey,
        "Normal accommodation must not have a CNA or working capacity of 0",
        ErrorCode.ZeroCapacityForNonSpecialistNormalAccommodationNotAllowed,
      )
    }
  }
}

private fun isCapacityValid(
  workingCapacity: Int,
  certifiedNormalAccommodation: Int,
  accommodationType: AccommodationType,
  specialistCellTypes: Set<SpecialistCellType>? = null,
): Boolean {
  val cellIsSpecialistCellAllowingZeroCapacity =
    (specialistCellTypes?.isNotEmpty() ?: false && specialistCellTypes.all { it.affectsCapacity }) || accommodationType != AccommodationType.NORMAL_ACCOMMODATION
  return cellIsSpecialistCellAllowingZeroCapacity || (certifiedNormalAccommodation != 0 && workingCapacity != 0)
}

fun isCapacityRequired(
  typesToCheck: Set<SpecialistCellType>,
  accommodationType: AccommodationType = AccommodationType.NORMAL_ACCOMMODATION,
): Boolean = accommodationType == AccommodationType.NORMAL_ACCOMMODATION &&
  (typesToCheck.isEmpty() || typesToCheck.any { !it.affectsCapacity })

// Serialise the top-level accommodation-type / used-for sets captured on a certification approval request,
// sorted for deterministic output. Returns null for an empty set so the field stays unset.
@JvmName("accommodationTypesToCsvOrNull")
fun Collection<AccommodationType>.toCsvOrNull(): String? = sortedBy { it.sequence }.joinToString(",") { it.name }.takeIf { it.isNotEmpty() }

@JvmName("usedForTypesToCsvOrNull")
fun Collection<UsedForType>.toCsvOrNull(): String? = sortedBy { it.sequence }.joinToString(",") { it.name }.takeIf { it.isNotEmpty() }

enum class ResidentialHousingType(
  val description: String,
  val sequence: Int = 99,
) {
  HEALTHCARE("Healthcare", 1),
  HOLDING_CELL("Holding Cell", 2),
  NORMAL_ACCOMMODATION("Normal Accommodation", 3),
  RECEPTION("Reception", 4),
  SEGREGATION("Segregation", 5),
  SPECIALIST_CELL("Specialist Cell", 6),
  OTHER_USE("Other Use", 99),
  ;

  fun mapToAccommodationType(): AccommodationType = when (this) {
    NORMAL_ACCOMMODATION -> AccommodationType.NORMAL_ACCOMMODATION
    HEALTHCARE -> AccommodationType.HEALTHCARE_INPATIENTS
    SEGREGATION -> AccommodationType.CARE_AND_SEPARATION

    SPECIALIST_CELL,
    HOLDING_CELL,
    OTHER_USE,
    RECEPTION,
    -> AccommodationType.OTHER_NON_RESIDENTIAL
  }
}
