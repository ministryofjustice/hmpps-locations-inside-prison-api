package uk.gov.justice.digital.hmpps.locationsinsideprison.service

import com.fasterxml.jackson.annotation.JsonInclude
import com.microsoft.applicationinsights.TelemetryClient
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityNotFoundException
import jakarta.validation.ValidationException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CellAttributes
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CellCertificateDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CellDraftUpdateRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CellInformation
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CellInitialisationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CellMarkChangeRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CellSanitationChangeRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CertificationApprovalRequestDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CreateResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CreateWingAndStructureRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LegacyLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationGroupDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationPrefixDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PatchResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PrisonHierarchyDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.ResidentialStructuralType
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.UnArchiveLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.UpdateLocationLocalNameRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.addCellToParent
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.tidyLocalName
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.AccommodationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.Cell
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.CellCertificateLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ConvertedCellType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.DeactivatedReason
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LinkedTransaction
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.Location
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LocationAttribute
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LocationSummary
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LocationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ResidentialAttributeType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ResidentialHousingType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ResidentialLocationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.SpecialistCellType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.TransactionType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.UsedForType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.isCapacityRequired
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.CellCertificateRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.CellLocationRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.LinkedTransactionRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.LocationRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.ResidentialLocationRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.SignedOperationCapacityRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.validateCapacity
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ApprovalRequestRequiresReasonForChangeException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.BulkPermanentDeactivationNotAllowedException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.BulkPermanentDeactivationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.CapacityException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.CellWithSpecialistCellTypes
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ChangesCannotBeMadeWithoutCertificationApprovalException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.DeactivateLocationsRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.DuplicateCellMarkForSameHierarchyException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.DuplicateLocalNameForSameHierarchyException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ErrorCode
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationAlreadyExistsException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationCannotBeCreatedWithPendingApprovalException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationCannotBeDeletedWhenNotDraftException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationCannotBeReactivatedException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationCannotBeUnarchivedException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationContainsPrisonersException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationNotFoundException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationPrefixNotFoundException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationResidentialResource.AllowedAccommodationTypeForConversion
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.NonResidentialParentCannotBeArchivedException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.PendingApprovalOnLocationCannotBeUpdatedException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.PermanentDeactivationRequiresApprovalException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.PermanentlyDeactivatedUpdateNotAllowedException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ReactivateLocationsRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ReasonForDeactivationMustBeProvidedException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.SpecialistCellTypeChangesRequireCertificationApprovalException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.UpdateCapacityRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.UpdateNotAllowedAsConvertedCellException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.UsedForTypesOnlyForNormalAccommodationException
import java.lang.Boolean.TRUE
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime.now
import java.util.*
import java.util.function.Predicate
import kotlin.jvm.optionals.getOrNull
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.Location as LocationDTO

@Service
@Transactional(readOnly = true)
class LocationService(
  private val sharedLocationService: SharedLocationService,
  private val locationRepository: LocationRepository,
  private val residentialLocationRepository: ResidentialLocationRepository,
  private val signedOperationCapacityRepository: SignedOperationCapacityRepository,
  private val cellLocationRepository: CellLocationRepository,
  private val cellCertificateRepository: CellCertificateRepository,
  private val linkedTransactionRepository: LinkedTransactionRepository,
  private val entityManager: EntityManager,
  private val prisonerLocationService: PrisonerLocationService,
  private val prisonService: PrisonService,
  private val clock: Clock,
  private val telemetryClient: TelemetryClient,
  private val locationGroupFromPropertiesService: LocationGroupFromPropertiesService,
  private val activePrisonService: ActivePrisonService,
  private val cellCertificateService: CellCertificateService,
  private val approvalDecisionService: ApprovalDecisionService,
  @param:Qualifier("residentialGroups") private val groupsProperties: Properties,
) {
  companion object {
    val log: Logger = LoggerFactory.getLogger(this::class.java)
  }

  fun getLocationById(
    id: UUID,
    includeChildren: Boolean = false,
    includeHistory: Boolean = false,
    formatLocalName: Boolean = false,
    includeCurrentCertificate: Boolean = false,
  ): LocationDTO? {
    val locationFound = locationRepository.findById(id).getOrNull()
    return locationFound?.toDto(
      includeChildren = includeChildren,
      includeHistory = includeHistory,
      formatLocalName = formatLocalName,
      cellCertificateLocation = getCurrentCertificateForLocation(includeCurrentCertificate, locationFound),
    )
  }

  private fun getCurrentCertificateForLocation(
    includeCurrentCertificate: Boolean,
    locationFound: Location,
  ): CellCertificateLocation? = if (includeCurrentCertificate) {
    (locationFound as? ResidentialLocation)
      ?.let { residentialLocation -> getCurrentCellCertificateForLocation(residentialLocation) }
  } else {
    null
  }

  fun getTransaction(txId: UUID) = linkedTransactionRepository.findById(txId).getOrNull()?.toDto()

  @Transactional
  fun deleteLocation(id: UUID): LocationDTO = locationRepository.findById(id).getOrNull()?.also { locationToDelete ->
    val locationsAffected = locationToDelete.findSubLocations(true).plus(locationToDelete)
    if (!locationsAffected.all { it.isDraft() }) {
      throw LocationCannotBeDeletedWhenNotDraftException("Cannot delete locations that are not in DRAFT state")
    }

    val locationsToDelete = locationsAffected.map { it.getKey() }
    val tx = sharedLocationService.createLinkedTransaction(
      prisonId = locationToDelete.prisonId,
      type = TransactionType.DELETE,
      detail = "Deleted locations: $locationsToDelete",
    )

    locationsAffected.forEach {
      locationRepository.deleteLocationById(it.id!!)
    }

    log.info("Deleted locations: $locationsToDelete")
    telemetryClient.trackEvent(
      "Deleted Locations",
      mapOf(
        "locations" to locationsToDelete.joinToString(","),
      ),
      null,
    )
    tx.txEndTime = now(clock)
  }?.toDto(includeChildren = true)
    ?: throw LocationNotFoundException(id.toString())

  fun getLocationByPrison(prisonId: String): List<LocationDTO> = locationRepository.findAllByPrisonIdOrderByPathHierarchy(prisonId)
    .filter { !it.isPermanentlyDeactivated() }
    .map {
      it.toDto()
    }
    .sortedBy { it.getKey() }

  fun getLocationGroupsForPrison(prisonId: String): List<LocationGroupDto> {
    val groups = locationGroupFromPropertiesService.getLocationGroups(prisonId)
    return groups.ifEmpty {
      residentialLocationRepository.findAllByPrisonIdAndParentIsNull(prisonId)
        .filter { it.isActiveAndAllParentsActive() && it.isStructural() }
        .map {
          it.toLocationGroupDto()
        }
        .sortedWith(NaturalOrderComparator())
    }
  }

  fun getPrisonResidentialHierarchy(
    prisonId: String,
    includeVirtualLocations: Boolean = false,
    maxLevel: Int? = null,
    includeInactive: Boolean = false,
    parentPathHierarchy: String? = null,
  ): List<PrisonHierarchyDto> = (
    parentPathHierarchy?.let {
      residentialLocationRepository.findOneByPrisonIdAndPathHierarchy(prisonId, parentPathHierarchy)
        ?.getResidentialLocationsBelowThisLevel()
        ?: throw LocationNotFoundException("$prisonId-$parentPathHierarchy")
    }
      ?: residentialLocationRepository.findAllByPrisonIdAndParentIsNull(prisonId)
    )
    .filter {
      if (includeInactive) {
        !it.isPermanentlyDeactivated()
      } else {
        it.isActiveAndAllParentsActive()
      } &&
        (it.isStructural() || it.isCell() || (includeVirtualLocations && it.isVirtualResidentialLocation()))
    }
    .map {
      it.toPrisonHierarchyDto(maxLevel, includeInactive)
    }
    .sortedWith(NaturalOrderComparator())

  fun getLocationPrefixFromGroup(prisonId: String, group: String): LocationPrefixDto {
    val agencyGroupKey = "${prisonId}_$group"

    val pattern = groupsProperties.getProperty(agencyGroupKey)
      ?: throw LocationPrefixNotFoundException(agencyGroupKey)

    val locationPrefix = pattern
      .replace(".", "")
      .replace("+", "")

    return LocationPrefixDto(locationPrefix)
  }

  fun getCellLocationsForGroup(prisonId: String, groupName: String): List<LocationDTO> = cellsInGroup(
    prisonId,
    groupName,
    cellLocationRepository.findAllByPrisonIdAndStatus(prisonId, LocationStatus.ACTIVE),
  )
    .toMutableList()
    .map { it.toDto() }
    .sortedWith(NaturalOrderComparator())

  private fun cellsInGroup(
    prisonId: String,
    groupName: String?,
    cellsToFilter: List<Cell>,
  ): List<Cell> = if (groupName != null) {
    cellsToFilter.filter(locationGroupFilter(prisonId, groupName)::test)
  } else {
    cellsToFilter
  }

  private fun locationGroupFilter(prisonId: String, groupName: String): Predicate<Location> = try {
    locationGroupFromPropertiesService.locationGroupFilter(prisonId, groupName)
  } catch (_: EntityNotFoundException) {
    fallBackLocationGroupFilter(groupName)
  }

  private fun fallBackLocationGroupFilter(groupName: String): Predicate<Location> {
    val prefixToMatch = "${groupName.replace('_', '-')}-"
    return Predicate { it.getPathHierarchy().startsWith(prefixToMatch) }
  }

  fun getLocationByKey(key: String, includeChildren: Boolean = false, includeHistory: Boolean = false, includeCurrentCertificate: Boolean = false): LocationDTO? {
    val locationFound = locationRepository.findOneByKey(key)
    return locationFound?.toDto(
      includeChildren = includeChildren,
      includeHistory = includeHistory,
      cellCertificateLocation = getCurrentCertificateForLocation(includeCurrentCertificate, locationFound),
    )
  }

  fun getLocationsByKeys(keys: List<String>): List<LocationDTO> = locationRepository.findAllByKeys(keys)
    .map { it.toDto() }
    .sortedBy { it.getKey() }

  fun getLocations(
    pageable: Pageable = PageRequest.of(0, 20, Sort.by("id")),
    includeDraft: Boolean = true,
  ): Page<LegacyLocation> = (
    if (includeDraft) {
      locationRepository.findAll(pageable)
    } else {
      locationRepository.findAllExceptDraft(pageable)
    }
    ).map(Location::toLegacyDto)

  fun getLocationByPrisonAndLocationType(
    prisonId: String,
    locationType: LocationType,
    sortByLocalName: Boolean = false,
    formatLocalName: Boolean = false,
  ): List<LocationDTO> {
    val rawResult = locationRepository.findAllByPrisonIdAndLocationTypeOrderByPathHierarchy(prisonId, locationType)
      .filter { it.isActive() }
      .map { it.toDto(formatLocalName = formatLocalName) }

    return if (sortByLocalName) {
      rawResult.sortedBy { it.localName }
    } else {
      rawResult.sortedBy { it.getKey() }
    }
  }

  @Transactional
  fun createResidentialLocation(request: CreateResidentialLocationRequest): LocationDTO {
    val parentLocation = request.parentId?.let {
      locationRepository.findById(it).getOrNull() ?: throw LocationNotFoundException(it.toString())
    } ?: request.parentLocationKey?.let {
      locationRepository.findOneByKey(it) ?: throw LocationNotFoundException(it)
    }

    sharedLocationService.checkParentValid(
      parentLocation = parentLocation,
      code = request.code,
      prisonId = request.prisonId,
    ) // check that code doesn't clash with the existing location

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = request.prisonId,
      TransactionType.LOCATION_CREATE,
      "Create residential location ${request.code} in prison ${request.prisonId} under ${parentLocation?.getKey() ?: "top level"}",
    )

    val certificationApprovalRequired = activePrisonService.isCertificationApprovalRequired(request.prisonId)

    val locationToCreate = request.toNewEntity(
      sharedLocationService.getUsername(),
      clock,
      linkedTransaction = linkedTransaction,
      createInDraft = certificationApprovalRequired,
      parentLocation = parentLocation,
    )

    val capacityChanged = request.isCell() && request.capacity != null

    val createdLocation = locationRepository.save(locationToCreate)

    log.info("Created Residential Location [${createdLocation.getKey()}]")
    sharedLocationService.trackLocationUpdate(createdLocation, "Created Residential Location")

    return createdLocation.toDto(includeParent = capacityChanged && !certificationApprovalRequired).also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  @Transactional
  fun createWing(request: CreateWingAndStructureRequest): LocationDTO {
    locationRepository.findOneByPrisonIdAndPathHierarchy(request.prisonId, request.wingCode)
      ?.let { throw LocationAlreadyExistsException("${request.prisonId}-${request.wingCode}") }

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = request.prisonId,
      TransactionType.LOCATION_CREATE,
      "Create wing ${request.wingCode} in prison ${request.prisonId}",
    )

    val wing = request.toEntity(
      createdBy = sharedLocationService.getUsername(),
      clock = clock,
      linkedTransaction = linkedTransaction,
    )
    return locationRepository.save(wing).toDto(includeChildren = true, includeNonResidential = false).also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  @Transactional
  fun createCells(createCellsRequest: CellInitialisationRequest): LocationDTO {
    val parentLocation = createCellsRequest.parentLocation?.let {
      residentialLocationRepository.findById(it).getOrNull() ?: throw LocationNotFoundException(it.toString())
    }

    createCellsRequest.newLevelAboveCells?.let { newLevel ->
      with(newLevel) {
        // check that code doesn't clash with the existing location
        sharedLocationService.checkParentValid(
          parentLocation = parentLocation,
          code = levelCode,
          prisonId = createCellsRequest.prisonId,
        )
        // check that the locationType is valid against the wing structure
        parentLocation?.getNextLevelTypeWithinStructure()?.let { nextLevelType ->
          if (nextLevelType != newLevel.locationType) {
            throw ValidationException("The new level type [${newLevel.locationType}] must be the same as the agreed structure [$nextLevelType]")
          }
        }
        // check that local-name is unique in this hierarchy
        levelLocalName.tidyLocalName()?.let { localName ->
          if (findAllByPrisonIdTopParentAndLocalName(
              prisonId = createCellsRequest.prisonId,
              localName = localName,
              parentLocationId = parentLocation?.id,
            ).any()
          ) {
            throw DuplicateLocalNameForSameHierarchyException(
              localName = localName,
              topLocationKey = parentLocation?.getKey() ?: createCellsRequest.prisonId,
            )
          }
        }
      }
    }

    if (createCellsRequest.newLevelAboveCells == null && parentLocation == null) {
      throw ValidationException("Either a parent location or new level above cells must be provided")
    }

    if (TRUE == parentLocation?.hasPendingCertificationApproval()) {
      throw LocationCannotBeCreatedWithPendingApprovalException(parentLocation.getKey())
    }

    val linkedTransaction = createCellsRequest.newLevelAboveCells?.let {
      sharedLocationService.createLinkedTransaction(
        prisonId = createCellsRequest.prisonId,
        TransactionType.LOCATION_CREATE,
        "Creating locations ${it.locationType} ${it.levelCode} in prison ${createCellsRequest.prisonId}",
      )
    } ?: createCellsRequest.cells?.let {
      sharedLocationService.createLinkedTransaction(
        prisonId = createCellsRequest.prisonId,
        TransactionType.LOCATION_CREATE,
        "Creating cells ${createCellsRequest.cells.joinToString { it.code }} in prison ${createCellsRequest.prisonId}",
      )
    } ?: throw ValidationException("Either a new level above cells must be provided or the cells")

    val newLocation = createCellsRequest.newLevelAboveCells?.let {
      residentialLocationRepository.saveAndFlush(
        it.createLocation(
          prisonId = createCellsRequest.prisonId,
          createdBy = sharedLocationService.getUsername(),
          clock = clock,
          linkedTransaction = linkedTransaction,
          parentLocation = parentLocation,
        ),
      )
    }

    val parentAboveCells = newLocation ?: parentLocation!!

    createCellsRequest.cells?.let { cells ->
      cells.forEach { cell ->
        // check that code doesn't clash with the existing location
        sharedLocationService.checkParentValid(
          parentLocation = parentAboveCells,
          code = cell.code,
          prisonId = createCellsRequest.prisonId,
        )
      }

      checkForDuplicateCellMarks(cells, parentAboveCells)

      val createdCells = createCellsRequest.createCells(
        createdBy = sharedLocationService.getUsername(),
        clock = clock,
        linkedTransaction = linkedTransaction,
        parentLocation = parentAboveCells,
      )
      log.info("Created ${createdCells?.size} cells under location ${parentAboveCells.getKey()}")
    }

    return residentialLocationRepository.save(parentAboveCells).toDto(
      includeChildren = true,
      includeNonResidential = false,
    ).also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  private fun checkForDuplicateCellMarks(
    cells: Set<CellInformation>,
    parent: ResidentialLocation,
  ) {
    val firstSeenByCellMark = HashMap<String, CellInformation>()
    val duplicate = cells.firstNotNullOfOrNull { cell ->
      val mark = cell.cellMark ?: return@firstNotNullOfOrNull null
      val firstSeen = firstSeenByCellMark.putIfAbsent(mark, cell)
      if (firstSeen != null) firstSeen to cell else null
    }

    if (duplicate != null) {
      val cellMark = duplicate.first.cellMark!! // same as secondCell.cellMark
      throw DuplicateCellMarkForSameHierarchyException(
        cellMark = cellMark,
        topLocationKey = parent.getKey(),
      )
    }
  }

  @Transactional
  fun updateCells(cellDraftUpdateRequest: CellDraftUpdateRequest): LocationDTO {
    val parentLocation = cellDraftUpdateRequest.parentLocation.let {
      residentialLocationRepository.findById(it).getOrNull() ?: throw LocationNotFoundException(it.toString())
    }

    if (parentLocation.hasPendingCertificationApproval()) {
      throw LocationCannotBeCreatedWithPendingApprovalException(parentLocation.getKey())
    }

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = cellDraftUpdateRequest.prisonId,
      TransactionType.LOCATION_UPDATE,
      "Updating cells ${cellDraftUpdateRequest.cells.joinToString { it.code }} in prison ${cellDraftUpdateRequest.prisonId}",
    )
    val userOrSystemInContext = sharedLocationService.getUsername()

    // find editable-draft cells missing from `cellDraftUpdateRequest.cells` that are currently under this parentLocation.
    // Live cells and locked-draft cells (draft with a pending certification approval) are never sent in the request
    // and must not be deleted.
    val listOfIds = cellDraftUpdateRequest.cells.mapNotNull { it.id }
    val cellsToRemove = parentLocation.cellLocations().filter { cell ->
      cell.id !in listOfIds && cell.isDraft() && !cell.hasPendingCertificationApproval()
    }
    val deletedCells = cellsToRemove.size
    cellsToRemove.forEach { cell ->
      parentLocation.removeCell(cell)
      cellLocationRepository.deleteById(cell.id!!) // TODO: fix this so don't have to explicitly delete by ID
    }

    var createdCells = 0
    // create cells
    cellDraftUpdateRequest.cells.filter { it.id == null }.forEach { cell ->
      // check that code doesn't clash with the existing location
      sharedLocationService.checkParentValid(
        parentLocation = parentLocation,
        code = cell.code,
        prisonId = cellDraftUpdateRequest.prisonId,
      )
      cellLocationRepository.save(
        addCellToParent(
          prisonId = cellDraftUpdateRequest.prisonId,
          accommodationType = cellDraftUpdateRequest.accommodationType,
          cellsUsedFor = cellDraftUpdateRequest.cellsUsedFor,
          cell = cell,
          parentLocation = parentLocation,
          createdBy = userOrSystemInContext,
          clock = clock,
          linkedTransaction = linkedTransaction,
        ),
      )
      createdCells = createdCells.inc()
    }

    // update cells
    var updatedCells = 0
    cellDraftUpdateRequest.cells.filter { it.id != null }.forEach { cell ->
      val cellToUpdate = cellLocationRepository.findById(cell.id!!)
        .orElseThrow { LocationNotFoundException(cell.id.toString()) }

      // only editable draft cells can be updated via this endpoint - never live or locked-draft cells
      if (!cellToUpdate.isDraft() || cellToUpdate.hasPendingCertificationApproval()) {
        throw ValidationException("Cannot update cell ${cellToUpdate.getKey()} - it is not an editable draft")
      }

      // update the cell
      cellToUpdate.update(
        upsert = PatchResidentialLocationRequest(
          code = cell.code,
          accommodationType = cellDraftUpdateRequest.accommodationType,
          usedFor = cellDraftUpdateRequest.cellsUsedFor ?: emptySet(),
          cellMark = cell.cellMark,
          inCellSanitation = cell.inCellSanitation,
        ),
        userOrSystemInContext = userOrSystemInContext,
        clock = clock,
        linkedTransaction = linkedTransaction,
      )

      cellToUpdate.updateCellSpecialistCellTypes(
        specialistCellTypes = cell.specialistCellTypes ?: emptySet(),
        userOrSystemInContext = userOrSystemInContext,
        clock = clock,
        linkedTransaction = linkedTransaction,
      )
      cellToUpdate.setCapacity(
        maxCapacity = cell.maxCapacity,
        workingCapacity = cell.workingCapacity,
        certifiedNormalAccommodation = cell.certifiedNormalAccommodation,
        userOrSystemInContext = userOrSystemInContext,
        amendedDate = now(clock),
        linkedTransaction = linkedTransaction,
      )
      updatedCells = updatedCells.inc()
    }

    return parentLocation.toDto(
      includeChildren = true,
      includeNonResidential = false,
    ).also {
      linkedTransaction.txEndTime = now(clock)
      val txMessage =
        "Created $createdCells, updated $updatedCells and deleted $deletedCells cells under location ${parentLocation.getKey()}"
      linkedTransaction.transactionDetail = txMessage
      log.info(txMessage)
    }
  }

  @Transactional
  fun updateResidentialLocation(id: UUID, patchLocationRequest: PatchResidentialLocationRequest): UpdateLocationResult {
    val residentialLocation =
      residentialLocationRepository.findById(id).orElseThrow { LocationNotFoundException(id.toString()) }

    return applyPatch(residentialLocation, patchLocationRequest)
  }

  @Transactional
  fun updateResidentialLocation(
    key: String,
    patchLocationRequest: PatchResidentialLocationRequest,
  ): UpdateLocationResult {
    val residentialLocation = residentialLocationRepository.findOneByKey(key) ?: throw LocationNotFoundException(key)

    return applyPatch(residentialLocation, patchLocationRequest)
  }

  private fun applyPatch(
    residentialLocation: ResidentialLocation,
    patchLocationRequest: PatchResidentialLocationRequest,
  ): UpdateLocationResult {
    if (residentialLocation.hasPendingCertificationApproval()) {
      throw PendingApprovalOnLocationCannotBeUpdatedException(residentialLocation.getKey())
    }

    var linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = residentialLocation.prisonId,
      TransactionType.LOCATION_UPDATE,
      "Update residential location ${residentialLocation.getKey()}",
    )
    var locationToPatch = residentialLocation
    var patchToApply = patchLocationRequest

    if (isBecomingOrLeavingCell(residentialLocation, patchLocationRequest)) {
      changeStoredClass(residentialLocation, patchLocationRequest.locationType!!, linkedTransaction)
      // The session has been cleared, so carry on with managed copies. The type is already changed and recorded,
      // so it is not applied again.
      locationToPatch = residentialLocationRepository.findById(residentialLocation.id!!)
        .orElseThrow { LocationNotFoundException(residentialLocation.id.toString()) }
      linkedTransaction = entityManager.find(LinkedTransaction::class.java, linkedTransaction.transactionId)
      patchToApply = patchLocationRequest.copy(locationType = null)
    }

    return sharedLocationService.patchLocation(locationToPatch, patchToApply, linkedTransaction).also {
      sharedLocationService.trackLocationUpdate(it.location)
      linkedTransaction.txEndTime = now(clock)
    }
  }

  /**
   * Whether a location is a cell is decided by its stored class (single-table inheritance), not by its location type.
   * Changing the type alone would leave, say, an area typed as a cell but still loaded as a plain residential location,
   * so capacity changes to it would be ignored (MAPB-999).
   */
  private fun isBecomingOrLeavingCell(location: ResidentialLocation, patchLocationRequest: PatchResidentialLocationRequest): Boolean {
    val newType = patchLocationRequest.locationType?.baseType ?: return false
    return (newType == LocationType.CELL) != (location is Cell)
  }

  /**
   * Changes the stored class the same way the NOMIS sync does ([SyncService]), recording the type change first. This
   * clears the session, so the caller must reload anything it still needs.
   */
  private fun changeStoredClass(
    location: ResidentialLocation,
    newType: ResidentialLocationType,
    linkedTransaction: LinkedTransaction,
  ) {
    val id = location.id!!
    location.addHistory(
      LocationAttribute.LOCATION_TYPE,
      location.locationType.description,
      newType.baseType.description,
      sharedLocationService.getUsername(),
      now(clock),
      linkedTransaction,
    )
    if (location is Cell) {
      location.convertToNonCell()
    }
    locationRepository.updateLocationType(id, newType.baseType.name)
    if (newType.baseType == LocationType.CELL) {
      locationRepository.updateResidentialHousingType(
        id,
        location.residentialHousingType.name,
        location.residentialHousingType.mapToAccommodationType().name,
      )
    }
    entityManager.flush()
    entityManager.clear()

    log.info("${location.getKey()}: now stored as a ${if (newType.baseType == LocationType.CELL) "cell" else "residential location"} as its type is ${newType.baseType}")
  }

  @Transactional
  fun updateCellMark(id: UUID, cellMarkChangeRequest: CellMarkChangeRequest): LocationDTO {
    val cell =
      cellLocationRepository.findById(id).orElseThrow { LocationNotFoundException(id.toString()) }

    if (cell.hasPendingCertificationApproval()) {
      throw PendingApprovalOnLocationCannotBeUpdatedException(cell.getKey())
    }

    if (findAllByPrisonIdTopParentAndCellMark(
        prisonId = cell.prisonId,
        cellMark = cellMarkChangeRequest.cellMark,
        parentLocationId = cell.getParent()?.id,
      ).any { it.id != id }
    ) {
      throw DuplicateCellMarkForSameHierarchyException(
        cellMark = cellMarkChangeRequest.cellMark,
        topLocationKey = cell.getParent()?.getKey() ?: cell.prisonId,
      )
    }

    var linkedTransaction: LinkedTransaction? = null

    if (activePrisonService.isCertificationApprovalRequired(cell.prisonId) && !cell.isDraft()) {
      if (cellMarkChangeRequest.reasonForChange.isNullOrBlank()) {
        throw ApprovalRequestRequiresReasonForChangeException(cell.getKey())
      }

      cell.requestApprovalForCellMarkChange(
        cellMarkChange = cellMarkChangeRequest.cellMark,
        reasonForChange = cellMarkChangeRequest.reasonForChange,
        requestedDate = now(clock),
        requestedBy = sharedLocationService.getUsername(),
      )
    } else {
      linkedTransaction = sharedLocationService.createLinkedTransaction(
        prisonId = cell.prisonId,
        TransactionType.LOCATION_UPDATE,
        "Update cell mark ${cell.getKey()}",
      )
      cell.setCellDoorMark(
        cellMarkChangeRequest.cellMark,
        amendedBy = sharedLocationService.getUsername(),
        amendedDate = now(clock),
        linkedTransaction = linkedTransaction,
      )
    }

    cellLocationRepository.saveAndFlush(cell)
    return cell.toDto().also {
      sharedLocationService.trackLocationUpdate(it)
      linkedTransaction?.txEndTime = now(clock)
    }
  }

  @Transactional
  fun updateCellSanitation(id: UUID, cellSanitationChangeRequest: CellSanitationChangeRequest): LocationDTO {
    val cell =
      cellLocationRepository.findById(id).orElseThrow { LocationNotFoundException(id.toString()) }

    if (cell.hasPendingCertificationApproval()) {
      throw PendingApprovalOnLocationCannotBeUpdatedException(cell.getKey())
    }

    var linkedTransaction: LinkedTransaction? = null

    if (activePrisonService.isCertificationApprovalRequired(cell.prisonId) && !cell.isDraft()) {
      if (cellSanitationChangeRequest.reasonForChange.isNullOrBlank()) {
        throw ApprovalRequestRequiresReasonForChangeException(cell.getKey())
      }

      cell.requestApprovalForCellSanitationChange(
        inCellSanitationChange = cellSanitationChangeRequest.inCellSanitation,
        reasonForChange = cellSanitationChangeRequest.reasonForChange,
        requestedDate = now(clock),
        requestedBy = sharedLocationService.getUsername(),
      )
    } else {
      linkedTransaction = sharedLocationService.createLinkedTransaction(
        prisonId = cell.prisonId,
        TransactionType.LOCATION_UPDATE,
        "Update cell sanitation ${cell.getKey()}",
      )
      cell.setSanitationOfCell(
        cellSanitationChangeRequest.inCellSanitation,
        amendedBy = sharedLocationService.getUsername(),
        amendedDate = now(clock),
        linkedTransaction = linkedTransaction,
      )
    }

    cellLocationRepository.saveAndFlush(cell)
    return cell.toDto().also {
      sharedLocationService.trackLocationUpdate(it)
      linkedTransaction?.txEndTime = now(clock)
    }
  }

  @Transactional
  fun updateResidentialLocationUsedForTypes(id: UUID, usedFor: Set<UsedForType>): LocationDTO {
    val residentialLocation = residentialLocationRepository.findById(id)
      .orElseThrow { LocationNotFoundException(id.toString()) }

    if (residentialLocation.hasPendingCertificationApproval()) {
      throw PendingApprovalOnLocationCannotBeUpdatedException(residentialLocation.getKey())
    }

    // Used for types are only applicable to normal accommodation cells. When the endpoint targets a single
    // cell directly it must be a normal accommodation cell; cascading from a parent silently skips any
    // non-normal cells below it.
    if (residentialLocation is Cell && residentialLocation.accommodationType != AccommodationType.NORMAL_ACCOMMODATION) {
      throw UsedForTypesOnlyForNormalAccommodationException(residentialLocation.getKey())
    }

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = residentialLocation.prisonId,
      TransactionType.LOCATION_UPDATE,
      "Updated Used for types for below location ${residentialLocation.getKey()}",
    )

    val updatedCells = residentialLocation.updateCellUsedFor(
      usedFor,
      sharedLocationService.getUsername(),
      clock,
      linkedTransaction,
    )

    if (activePrisonService.isCertificationApprovalRequired(residentialLocation.prisonId)) {
      updatedCells.forEach { cellCertificateService.updateUsedForTypesInCurrentCertificate(it) }
    }

    log.info("Updated Used for types for below Location [$residentialLocation.getKey()]")
    sharedLocationService.trackLocationUpdate(residentialLocation, "Updated Used For Type below Residential Location")

    return residentialLocation.toDto(includeChildren = true, includeNonResidential = false).also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  @Transactional
  fun updateCellCapacity(
    id: UUID,
    maxCapacity: Int,
    workingCapacity: Int,
    certifiedNormalAccommodation: Int? = null,
    linkedTransaction: LinkedTransaction? = null,
    temporaryWorkingCapacityChange: Boolean = false,
    reasonForChange: String? = null,
  ): Pair<LocationDTO, CertificationApprovalRequestDto?> {
    val locCapChange = residentialLocationRepository.findById(id)
      .orElseThrow { LocationNotFoundException(id.toString()) }

    if (locCapChange.hasPendingCertificationApproval()) {
      throw PendingApprovalOnLocationCannotBeUpdatedException(locCapChange.getKey())
    }

    if (locCapChange.isPermanentlyDeactivated()) {
      throw PermanentlyDeactivatedUpdateNotAllowedException(locCapChange.getKey())
    }

    // Capacity is only held by cells and virtual locations; anything else would ignore the change and still return it
    if (locCapChange.isConvertedCell()) {
      throw UpdateNotAllowedAsConvertedCellException(locCapChange.getKey())
    }
    if (!locCapChange.isCell() && !locCapChange.isVirtualResidentialLocation()) {
      throw ValidationException("Location ${locCapChange.getKey()} is not a cell, so its capacity cannot be set")
    }

    val certificateValue = cellCertificateRepository.findByPrisonIdAndPathHierarchy(locCapChange.prisonId, locCapChange.getPathHierarchy())

    val workingCapacityChange = if (temporaryWorkingCapacityChange) {
      locCapChange.calcWorkingCapacity() - workingCapacity
    } else {
      (certificateValue?.workingCapacity ?: locCapChange.calcWorkingCapacity()) - workingCapacity
    }

    val maxCapacityChange = (certificateValue?.maxCapacity ?: locCapChange.calcMaxCapacity()) - maxCapacity
    val cna = certifiedNormalAccommodation ?: locCapChange.calcCertifiedNormalAccommodation()
    val cnaChange = (certificateValue?.certifiedNormalAccommodation ?: locCapChange.calcCertifiedNormalAccommodation()) - cna

    val prisonRequiresApprovalForChanges = activePrisonService.isCertificationApprovalRequired(locCapChange.prisonId)
    val certificateChangesRequested = workingCapacityChange != 0 || maxCapacityChange != 0 || cnaChange != 0

    // The request matches the certificate but not what the cell holds, e.g. after an import certified lower values
    // than the cell kept (an import never moves a working capacity the cell already holds). The certificate already
    // records these values, so the cell is brought into line with it without an approval request.
    // Each value is checked against the certificate itself: a temporary change works out its working capacity
    // difference from the cell, so no difference above does not mean the working capacity matches the certificate.
    // Inactive cells are left alone: they report a working capacity of 0 but keep the one they hold for reactivation.
    val matchesCertificateOnly = !certificateChangesRequested &&
      certificateValue != null &&
      locCapChange.isActiveAndAllParentsActive() &&
      maxCapacity == certificateValue.maxCapacity &&
      workingCapacity == certificateValue.workingCapacity &&
      cna == certificateValue.certifiedNormalAccommodation &&
      (
        maxCapacity != (locCapChange.capacity?.maxCapacity ?: 0) ||
          workingCapacity != (locCapChange.getCurrentlyHeldWorkingCapacity() ?: 0) ||
          cna != (locCapChange.capacity?.certifiedNormalAccommodation ?: 0)
        )
    val capacityChangesRequested = certificateChangesRequested || matchesCertificateOnly

    var locationUpdated: LocationDTO = locCapChange.toDto(includeNonResidential = false)
    var approvalRequestDto: CertificationApprovalRequestDto? = null
    var trackingTx = linkedTransaction

    if (capacityChangesRequested) {
      val wcTempChangeAllowed =
        prisonRequiresApprovalForChanges && temporaryWorkingCapacityChange && workingCapacityChange != 0 && maxCapacityChange == 0 && cnaChange == 0
      val changeMustBeApproved = prisonRequiresApprovalForChanges && !wcTempChangeAllowed && !matchesCertificateOnly && !locCapChange.isDraft()

      if (!locCapChange.isDraft()) {
        validateCapacityNotBelowOccupancy(
          locCapChange,
          prisonerLocationService.prisonersInLocations(locCapChange).size,
          maxCapacity,
          workingCapacity,
        )
      }

      trackingTx = linkedTransaction ?: sharedLocationService.createLinkedTransaction(
        prisonId = locCapChange.prisonId,
        type = TransactionType.CAPACITY_CHANGE,
        detail = "Capacities for ${locCapChange.getKey()} w/c changed from ${locCapChange.calcWorkingCapacity()} to $workingCapacity, max capacity changed from ${locCapChange.capacity?.maxCapacity} to $maxCapacity and CNA changed from ${locCapChange.capacity?.certifiedNormalAccommodation} to $cna",
      )
      // Virtual locations (RECP, COURT, TAP and CSWAP) are not on the cell certificate, so there is nothing to approve
      if (changeMustBeApproved && locCapChange is Cell) {
        validateCapacity(
          locationKey = locCapChange.getKey(),
          certifiedNormalAccommodation = cna,
          workingCapacity = workingCapacity,
          maxCapacity = maxCapacity,
          accommodationType = locCapChange.accommodationType,
          specialistCellTypes = locCapChange.getSpecialistCellTypesForCell(),
          temporarilyDeactivated = locCapChange.isTemporarilyDeactivated(),
        )
        trackingTx = linkedTransaction ?: sharedLocationService.createLinkedTransaction(
          prisonId = locCapChange.prisonId,
          type = TransactionType.REQUEST_CERTIFICATION_APPROVAL,
          detail = "Capacity request change for ${locCapChange.getKey()} w/c changing from ${locCapChange.calcWorkingCapacity()} to $workingCapacity, max capacity changing from ${locCapChange.capacity?.maxCapacity} to $maxCapacity and CNA changing from ${locCapChange.capacity?.certifiedNormalAccommodation} to $cna",
        )
        val approvalRequest = locCapChange.requestApprovalForCapacityChange(
          requestedDate = trackingTx.txStartTime,
          requestedBy = trackingTx.transactionInvokedBy,
          newWorkingCapacity = workingCapacity,
          newMaxCapacity = maxCapacity,
          newCna = cna,
          reasonForChange = reasonForChange,
        )
        approvalRequest.locations.forEach { subLocation ->
          // Current values come from the certificate when present; the requested values are always applied
          // so the pending capacity is correct even for a location without a certificate row.
          cellCertificateRepository.findByPrisonIdAndPathHierarchy(locCapChange.prisonId, subLocation.pathHierarchy)
            ?.let { currentCellCert ->
              subLocation.currentWorkingCapacity = currentCellCert.workingCapacity
              subLocation.currentMaxCapacity = currentCellCert.maxCapacity
              subLocation.currentCertifiedNormalAccommodation = currentCellCert.certifiedNormalAccommodation
            }
          subLocation.workingCapacity = workingCapacity
          subLocation.maxCapacity = maxCapacity
          subLocation.certifiedNormalAccommodation = cna
        }
        approvalRequest.refreshCapacities()
        cellLocationRepository.saveAndFlush(locCapChange)

        approvalRequestDto = approvalRequest.toDto()
      } else {
        locCapChange.setCapacity(
          maxCapacity = maxCapacity,
          workingCapacity = workingCapacity,
          certifiedNormalAccommodation = cna,
          userOrSystemInContext = sharedLocationService.getUsername(),
          amendedDate = now(clock),
          linkedTransaction = trackingTx,
        )

        telemetryClient.trackEvent(
          "Capacity updated",
          mapOf(
            "id" to id.toString(),
            "key" to locCapChange.getKey(),
            "maxCapacity" to maxCapacity.toString(),
            "workingCapacity" to workingCapacity.toString(),
            "CNA" to cna.toString(),
          ),
          null,
        )
      }
      locationUpdated = locCapChange.toDto(includeParent = !locCapChange.isDraft(), includeNonResidential = false)
    } else {
      log.warn("No capacity changes requested for location [${locCapChange.getKey()}]")
    }
    return Pair(locationUpdated, approvalRequestDto).also {
      trackingTx?.txEndTime = now(clock)
    }
  }

  @Transactional
  fun updateSpecialistCellTypes(id: UUID, specialistCellTypes: Set<SpecialistCellType>): LocationDTO {
    val cell = cellLocationRepository.findById(id)
      .orElseThrow { LocationNotFoundException(id.toString()) }

    if (cell.hasPendingCertificationApproval()) {
      throw PendingApprovalOnLocationCannotBeUpdatedException(cell.getKey())
    }
    if (cell.isPermanentlyDeactivated()) {
      throw PermanentlyDeactivatedUpdateNotAllowedException(cell.getKey())
    }

    val certificationApprovalRequired = activePrisonService.isCertificationApprovalRequired(cell.prisonId)
    if (certificationApprovalRequired) {
      val currentNumSpecialistTypes = cell.getSpecialistCellTypesForCell().count { it.affectsCapacity }
      val newNumSpecialistTypes = specialistCellTypes.count { it.affectsCapacity }
      if (currentNumSpecialistTypes != newNumSpecialistTypes) {
        throw SpecialistCellTypeChangesRequireCertificationApprovalException(cell.getKey())
      }
    }

    // Check that the workingCapacity is not set to 0 for normal accommodations when removing the specialist cell types
    if (isCapacityRequired(specialistCellTypes, cell.accommodationType) && cell.getCurrentlyHeldWorkingCapacity() == 0) {
      throw CapacityException(
        cell.getKey(),
        "Cannot removes specialist cell types for a normal accommodation with a working capacity of 0",
        ErrorCode.ZeroCapacityForNonSpecialistNormalAccommodationNotAllowed,
      )
    }

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = cell.prisonId,
      TransactionType.CELL_TYPE_CHANGES,
      "Update cell types for ${cell.getKey()}",
    )

    cell.updateSpecialistCellTypes(
      specialistCellTypes,
      sharedLocationService.getUsername(),
      clock,
      linkedTransaction,
    )
    log.info("Updated specialist cell types = $specialistCellTypes")

    if (certificationApprovalRequired) {
      cellCertificateService.updateSpecialistCellTypesInCurrentCertificate(cell)
    }

    telemetryClient.trackEvent(
      "Specialist cell types updated",
      mapOf(
        "id" to id.toString(),
        "key" to cell.getKey(),
        "specialistCellTypes" to specialistCellTypes.toString(),
      ),
      null,
    )
    return cell.toDto(includeParent = false, includeNonResidential = false).also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  @Transactional
  fun updateLocalName(id: UUID, updateLocationLocalNameRequest: UpdateLocationLocalNameRequest): LocationDTO {
    val location = locationRepository.findById(id)
      .orElseThrow { LocationNotFoundException(id.toString()) }

    if (location.isPermanentlyDeactivated()) {
      throw PermanentlyDeactivatedUpdateNotAllowedException(location.getKey())
    }

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = location.prisonId,
      if (location.isNonResidential()) TransactionType.LOCATION_UPDATE_NON_RESI else TransactionType.LOCATION_UPDATE,
      "Updated local name for ${location.getKey()}",
    )

    with(updateLocationLocalNameRequest) {
      // A name made only of spaces clears the name, as null does
      val tidiedLocalName = localName.tidyLocalName()
      if (tidiedLocalName != null) {
        val topLevelLocation = location.findTopLevelLocation()
        if (findAllByPrisonIdTopParentAndLocalName(
            prisonId = location.prisonId,
            localName = tidiedLocalName,
            parentLocationId = location.getParent()?.id,
          ).any { it.id != id }
        ) {
          throw DuplicateLocalNameForSameHierarchyException(
            localName = tidiedLocalName,
            topLocationKey = topLevelLocation.getKey(),
          )
        }
      }

      location.updateLocalName(
        localName = tidiedLocalName,
        userOrSystemInContext = updatedBy ?: sharedLocationService.getUsername(),
        clock = clock,
        linkedTransaction,
      )
    }

    if (activePrisonService.isCertificationApprovalRequired(location.prisonId)) {
      cellCertificateService.updateLocalNameInCurrentCertificate(location)
    }

    log.info("Location local name updated [${location.getKey()}")
    sharedLocationService.trackLocationUpdate(location, "Location local name updated")

    return location.toDto().also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  @Transactional
  fun deactivateLocations(locationsToDeactivate: DeactivateLocationsRequest): LocationChangeResult {
    val prisonId = locationsToDeactivate.locations.entries.firstOrNull()?.key?.let { id ->
      locationRepository.findById(id)
        .orElseThrow { LocationNotFoundException(id.toString()) }.prisonId
    } ?: throw LocationNotFoundException("No location found in request")

    val transactionInvokedBy = locationsToDeactivate.updatedBy ?: sharedLocationService.getUsername()
    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = prisonId,
      TransactionType.DEACTIVATION,
      "Deactivating locations",
      transactionInvokedBy = transactionInvokedBy,
    )

    val certificationApprovalRequired = activePrisonService.isCertificationApprovalRequired(prisonId)
    val approvalRequired = locationsToDeactivate.requiresApproval && certificationApprovalRequired

    val cellsBelowDeactivatedLocations = mutableSetOf<Cell>()
    val deactivatedLocations = mutableSetOf<Location>()
    val updatedLocations = mutableSetOf<Location>()

    locationsToDeactivate.locations.forEach { (id, deactivationDetail) ->
      val locationToDeactivate = locationRepository.findById(id)
        .orElseThrow { LocationNotFoundException(id.toString()) }

      checkForPrisonersInLocation(locationToDeactivate)

      with(deactivationDetail) {
        if (deactivationReason == DeactivatedReason.OTHER && deactivationReasonDescription.isNullOrBlank()) {
          throw ReasonForDeactivationMustBeProvidedException(locationToDeactivate.getKey())
        }

        if (locationToDeactivate is ResidentialLocation && approvalRequired) {
          if (locationsToDeactivate.reasonForChange == null) {
            throw ApprovalRequestRequiresReasonForChangeException(locationToDeactivate.getKey())
          }

          log.info("Requesting certification approval for deactivation of location [${locationToDeactivate.getKey()}]")
          val approvalRequest = locationToDeactivate.requestApprovalForDeactivation(
            requestedDate = linkedTransaction.txStartTime,
            requestedBy = linkedTransaction.transactionInvokedBy,
            workingCapacityChange = -locationToDeactivate.calcWorkingCapacity(),
            reasonForChange = locationsToDeactivate.reasonForChange,
            deactivatedReason = deactivationReason,
            deactivationReasonDescription = deactivationReasonDescription,
            proposedReactivationDate = proposedReactivationDate,
            planetFmReference = planetFmReference,
          )

          val locationHierarchy = approvalRequest.getTopLevelLocation() ?: throw LocationNotFoundException("No top level location")
          (listOf(locationHierarchy) + locationHierarchy.findSubLocations()).forEach { location ->
            cellCertificateRepository.findByPrisonIdAndPathHierarchy(locationToDeactivate.prisonId, location.pathHierarchy)?.let { currentCellCert ->
              location.currentWorkingCapacity = currentCellCert.workingCapacity
              location.currentMaxCapacity = currentCellCert.maxCapacity
              location.currentCertifiedNormalAccommodation = currentCellCert.certifiedNormalAccommodation
            }
            location.workingCapacity = 0
          }
          approvalRequest.refreshCapacities()
        }

        locationToDeactivate.temporarilyDeactivate(
          deactivatedReason = deactivationReason,
          deactivatedDate = now(clock),
          deactivationReasonDescription = deactivationReasonDescription,
          planetFmReference = planetFmReference,
          proposedReactivationDate = proposedReactivationDate,
          userOrSystemInContext = transactionInvokedBy,
          deactivatedLocations = deactivatedLocations,
          updatedLocations = updatedLocations,
          linkedTransaction = linkedTransaction,
          shortTermDeactivation = !approvalRequired,
        )

        locationRepository.saveAndFlush(locationToDeactivate)
        cellsBelowDeactivatedLocations.addAll(locationToDeactivate.cellLocations())
      }
    }

    if (!approvalRequired) {
      cellCertificateService.clearTemporaryMarkerWhereCertifiedAtZero(prisonId, cellsBelowDeactivatedLocations)
    }

    deactivatedLocations.forEach {
      sharedLocationService.trackLocationUpdate(it, "Temporarily Deactivated Location")
    }
    updatedLocations.forEach {
      sharedLocationService.trackLocationUpdate(it, "Updated Deactivated Location")
    }

    val deactivatedLocationsDto = deactivatedLocations.map {
      it.toDto(
        cellCertificateLocation = cellCertificateRepository.findByPrisonIdAndPathHierarchy(it.prisonId, it.getPathHierarchy()).takeIf { certificationApprovalRequired },
      )
    }.toSet()

    val updatedLocationsDto = deactivatedLocations.flatMap { deactivatedLoc ->
      deactivatedLoc.getParentLocations().map { it.toDto() }
    }.toSet()
      .plus(updatedLocations.map { it.toDto() })
      .minus(deactivatedLocationsDto)

    log.info("Deactivated ${deactivatedLocationsDto.size} locations and updated ${updatedLocationsDto.size} locations")
    return LocationChangeResult(
      auditType = AuditType.LOCATION_DEACTIVATED,
      changed = deactivatedLocationsDto.toList(),
      alsoAmended = updatedLocationsDto.toList(),
    ).also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  @Transactional
  fun permanentlyDeactivateLocations(
    permanentDeactivationRequest: BulkPermanentDeactivationRequest,
    activeLocationCanBePermDeactivated: Boolean = false,
  ): List<LocationDTO> {
    val deactivatedLocations = mutableSetOf<Location>()

    // Resolve and validate the whole request up-front, before opening a transaction, so a bad key
    // anywhere in the batch fails cleanly rather than after partial work.
    val locations = permanentDeactivationRequest.locations
      .ifEmpty { throw LocationNotFoundException("No location found in request") }
      .map { key -> locationRepository.findOneByKey(key) ?: throw LocationNotFoundException(key) }

    // A non-residential parent must be hidden, not archived (MAPB-670) - reject if any key is one.
    locations.firstOrNull { it.isNonResidential() && !it.isLeafLevel() }?.let {
      throw NonResidentialParentCannotBeArchivedException(it.getKey())
    }

    val prisonId = locations.first().prisonId

    // Certification approval is a residential-only concern, so it only blocks the batch when it
    // contains a residential location; a purely non-residential batch is never gated by it.
    if (locations.any { !it.isNonResidential() } && activePrisonService.isCertificationApprovalRequired(prisonId)) {
      throw BulkPermanentDeactivationNotAllowedException(prisonId)
    }

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = prisonId,
      TransactionType.PERMANENT_DEACTIVATION,
      "Permanently deactivating locations",
    )

    locations.forEach { locationToPermanentlyDeactivate ->
      if (locationToPermanentlyDeactivate.permanentlyDeactivate(
          reason = permanentDeactivationRequest.reason,
          deactivatedDate = now(clock),
          userOrSystemInContext = sharedLocationService.getUsername(),
          clock = clock,
          activeLocationCanBePermDeactivated = activeLocationCanBePermDeactivated,
          linkedTransaction = linkedTransaction,
        )
      ) {
        deactivatedLocations.add(locationToPermanentlyDeactivate)
      }
    }
    deactivatedLocations.forEach {
      sharedLocationService.trackLocationUpdate(it, "Permanently deactivated location")
    }
    return deactivatedLocations.map { it.toDto() }.also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  @Transactional
  fun updateDeactivatedDetails(
    id: UUID,
    deactivatedReason: DeactivatedReason,
    deactivationReasonDescription: String? = null,
    proposedReactivationDate: LocalDate? = null,
    planetFmReference: String? = null,
  ): LocationDTO {
    val locationToUpdate = locationRepository.findById(id)
      .orElseThrow { LocationNotFoundException(id.toString()) }

    if (deactivatedReason == DeactivatedReason.OTHER && deactivationReasonDescription.isNullOrBlank()) {
      throw ReasonForDeactivationMustBeProvidedException(locationToUpdate.getKey())
    }

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = locationToUpdate.prisonId,
      if (locationToUpdate.isNonResidential()) TransactionType.LOCATION_UPDATE_NON_RESI else TransactionType.LOCATION_UPDATE,
      "Temporarily deactivated location details updated for ${locationToUpdate.getKey()}",
    )

    if (locationToUpdate.isTemporarilyDeactivated()) {
      locationToUpdate.updateDeactivatedDetails(
        deactivatedReason = deactivatedReason,
        deactivationReasonDescription = deactivationReasonDescription,
        planetFmReference = planetFmReference,
        proposedReactivationDate = proposedReactivationDate,
        userOrSystemInContext = sharedLocationService.getUsername(),
        clock = clock,
        linkedTransaction = linkedTransaction,
      )

      telemetryClient.trackEvent(
        "Temporarily Deactivated Location Details Updated",
        mapOf(
          "id" to id.toString(),
          "prisonId" to locationToUpdate.prisonId,
          "path" to locationToUpdate.getPathHierarchy(),
        ),
        null,
      )
    }
    return locationToUpdate.toDto().also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  /**
   * Un-archives (restores) a permanently deactivated location back to a temporarily inactive state - visible again but
   * not available for use. Where certification approval is active for the prison the restore is routed through an
   * auto-approved approval request that also regenerates the cell certificate (see
   * [ApprovalDecisionService.unarchiveWithApproval]); otherwise the location is restored directly. The location itself
   * must be archived (not merely a descendant of an archived location).
   */
  @Transactional
  fun unarchiveLocation(id: UUID, request: UnArchiveLocationRequest): LocationDTO {
    val location = locationRepository.findById(id)
      .orElseThrow { LocationNotFoundException(id.toString()) }

    if (!location.isArchived()) {
      throw LocationCannotBeUnarchivedException(location.getKey())
    }

    // Un-archiving has to work from the top down. While a location above this one is still archived this one stays
    // permanently deactivated whatever its own status says, so nothing would visibly change - and the cells below it
    // cannot be restored yet, which would lose the capacity the archive recorded against them (MAPA-391).
    if (location.hasArchivedParent()) {
      throw LocationCannotBeUnarchivedException(location.getKey(), "a location above it is archived - un-archive that first")
    }

    if (request.deactivationReason == DeactivatedReason.OTHER && request.deactivationReasonDescription.isNullOrBlank()) {
      throw ReasonForDeactivationMustBeProvidedException(location.getKey())
    }

    if (location is ResidentialLocation && activePrisonService.isCertificationApprovalRequired(location.prisonId)) {
      approvalDecisionService.unarchiveWithApproval(location, request)
    } else {
      val linkedTransaction = sharedLocationService.createLinkedTransaction(
        prisonId = location.prisonId,
        type = TransactionType.REACTIVATION,
        detail = "Un-archiving location ${location.getKey()}",
      )
      location.unarchive(
        deactivatedReason = request.deactivationReason,
        deactivationReasonDescription = request.deactivationReasonDescription,
        userOrSystemInContext = sharedLocationService.getUsername(),
        clock = clock,
        linkedTransaction = linkedTransaction,
      )
      sharedLocationService.trackLocationUpdate(location, "Un-archived location")
      linkedTransaction.txEndTime = now(clock)
    }

    return location.toDto(includeChildren = true, includeParent = true)
  }

  @Transactional
  fun permanentlyDeactivateLocation(
    id: UUID,
    reasonForPermanentDeactivation: String,
  ): LocationDTO {
    val locationToArchive = locationRepository.findById(id)
      .orElseThrow { LocationNotFoundException(id.toString()) }

    // A non-residential parent must be removed from the list (hidden), not archived - archiving is
    // for leaf locations only (see MAPB-670).
    if (locationToArchive.isNonResidential() && !locationToArchive.isLeafLevel()) {
      throw NonResidentialParentCannotBeArchivedException(locationToArchive.getKey())
    }

    // Certification approval is a residential-only concern; non-residential archiving is never gated by it.
    if (!locationToArchive.isNonResidential() && activePrisonService.isCertificationApprovalRequired(locationToArchive.prisonId)) {
      throw PermanentDeactivationRequiresApprovalException(locationToArchive.getKey())
    }

    val wasActiveBefore = locationToArchive.isActiveAndAllParentsActive()
    if (wasActiveBefore) {
      checkForPrisonersInLocation(locationToArchive)
    }

    permanentlyDeactivateLocations(
      BulkPermanentDeactivationRequest(
        reason = reasonForPermanentDeactivation,
        locations = listOf(locationToArchive.getKey()),
      ),
      activeLocationCanBePermDeactivated = wasActiveBefore,
    )
    return locationToArchive.toDto(includeChildren = wasActiveBefore, includeParent = wasActiveBefore)
  }

  @Transactional
  fun updateCapacityOfCellLocations(capacitiesToUpdate: UpdateCapacityRequest): CapacityUpdateResult {
    val updatedCapacities = mutableSetOf<ResidentialLocation>()
    val audit = mutableMapOf<String, List<CapacityChanges>>()

    val prisonId = capacitiesToUpdate.locations.entries.firstOrNull()?.key?.let { key ->
      val prisonId = locationRepository.findOneByKey(key)?.prisonId ?: throw LocationNotFoundException(key)
      val certificationApprovalRequired = activePrisonService.isCertificationApprovalRequired(prisonId)
      if (certificationApprovalRequired && capacitiesToUpdate.reasonForChange.isNullOrEmpty()) {
        throw ApprovalRequestRequiresReasonForChangeException(key)
      }
      prisonId
    } ?: throw LocationNotFoundException("No location found in request")

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = prisonId,
      TransactionType.CAPACITY_CHANGE,
      "Updating cell capacities",
    )

    capacitiesToUpdate.locations.forEach { (key, capacityChange) ->
      val changes = mutableListOf<CapacityChanges>()
      val location = residentialLocationRepository.findOneByKey(key)
      if (location != null) {
        if (!location.isPermanentlyDeactivated()) {
          if (location is Cell) {
            with(capacityChange) {
              if (location.getMaxCapacity(includePending = true) != maxCapacity || location.getCurrentlyHeldWorkingCapacity() != workingCapacity) {
                try {
                  val oldWorkingCapacity = location.getCurrentlyHeldWorkingCapacity()
                  val oldMaxCapacity = location.getMaxCapacity(includePending = true)
                  val oldCertifiedNormalAccommodation = location.getCertifiedNormalAccommodation()
                  updateCellCapacity(
                    location.id!!,
                    maxCapacity = maxCapacity,
                    workingCapacity = workingCapacity,
                    certifiedNormalAccommodation = certifiedNormalAccommodation ?: 0,
                    linkedTransaction = linkedTransaction,
                  )
                  if (oldMaxCapacity != maxCapacity) {
                    changes.add(
                      CapacityChanges(
                        key,
                        message = "Max capacity from $oldMaxCapacity ==> $maxCapacity",
                        type = "maxCapacity",
                        previousValue = oldMaxCapacity,
                        newValue = maxCapacity,
                      ),
                    )
                  }
                  if (oldWorkingCapacity != workingCapacity) {
                    changes.add(
                      CapacityChanges(
                        key,
                        message = "Working capacity from $oldWorkingCapacity ==> $workingCapacity",
                        type = "workingCapacity",
                        previousValue = oldWorkingCapacity,
                        newValue = workingCapacity,
                      ),
                    )
                  }
                  if (oldCertifiedNormalAccommodation != certifiedNormalAccommodation) {
                    changes.add(
                      CapacityChanges(
                        key,
                        message = "Baseline CNA from $oldCertifiedNormalAccommodation ==> $certifiedNormalAccommodation",
                        type = "CNA",
                        previousValue = oldCertifiedNormalAccommodation,
                        newValue = certifiedNormalAccommodation,
                      ),
                    )
                  }
                  updatedCapacities.add(location)
                } catch (e: Exception) {
                  changes.add(CapacityChanges(key, message = "Update failed: ${e.message}"))
                }
              } else {
                changes.add(CapacityChanges(key, message = "Capacity not changed"))
              }

              location.cellMark = cellMark
              location.inCellSanitation = inCellSanitation
            }
          } else {
            changes.add(CapacityChanges(key, message = "Not a cell"))
          }
        } else {
          changes.add(CapacityChanges(key, message = "Archived location"))
        }
      } else {
        changes.add(CapacityChanges(key, message = "Location not found"))
      }
      audit[key] = changes
      log.info(
        "$key: ${
          changes.joinToString {
            if (it.type == null) {
              "$it.message"
            } else {
              "${it.type}: ${it.previousValue} ==> ${it.newValue}"
            }
          }
        }",
      )
    }
    val updatedLocationsDto = updatedCapacities.map { it.toDto() }.toSet()

    audit.flatMap { it.value }.forEach { l ->
      var trackMap = mapOf("key" to l.key, "message" to l.message)
      l.type?.let { trackMap = trackMap.plus(it to "${l.previousValue} ==> ${l.newValue}") }
      telemetryClient.trackEvent("CAPACITY_CHANGE", trackMap, null)
    }
    return CapacityUpdateResult(
      updatedLocations = LocationChangeResult(
        auditType = AuditType.LOCATION_AMENDED,
        changed = updatedLocationsDto.toList(),
        alsoAmended = updatedCapacities.flatMap { changed -> changed.getParentLocations().map { it.toDto() } }.toSet().toList(),
      ),
      audit = audit,
    ).also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  @Transactional
  fun reactivateLocations(locationsToReactivate: ReactivateLocationsRequest): LocationChangeResult {
    val locationsReactivated = mutableSetOf<Location>()
    val amendedLocations = mutableSetOf<Location>()

    val prisonId = locationsToReactivate.locations.entries.firstOrNull()?.key?.let { id ->
      locationRepository.findById(id)
        .orElseThrow { LocationNotFoundException(id.toString()) }.prisonId
    } ?: throw LocationNotFoundException("No location found in request")

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = prisonId,
      TransactionType.REACTIVATION,
      "Reactivating locations",
    )

    val approvalRequired = activePrisonService.isCertificationApprovalRequired(prisonId)

    locationsToReactivate.locations.forEach { (id, reactivationDetail) ->
      val locationToUpdate = locationRepository.findById(id)
        .orElseThrow { LocationNotFoundException(id.toString()) }

      if (locationToUpdate.isPermanentlyDeactivated()) {
        throw LocationCannotBeReactivatedException("Location [${locationToUpdate.getKey()}] permanently deactivated")
      }

      if (locationToUpdate is ResidentialLocation && !locationToUpdate.isShortTermInactive() && approvalRequired && !locationsToReactivate.forceReactivation) {
        throw ChangesCannotBeMadeWithoutCertificationApprovalException(prisonId)
      }

      sharedLocationService.reactivate(
        locationToReactivate = locationToUpdate,
        locationsReactivated = locationsReactivated,
        amendedLocations = amendedLocations,
        reactivationDetail = reactivationDetail,
        linkedTransaction = linkedTransaction,
      )
    }

    locationsReactivated.forEach { sharedLocationService.trackLocationUpdate(it, "Re-activated Location") }
    return LocationChangeResult(
      auditType = AuditType.LOCATION_REACTIVATED,
      changed = locationsReactivated.map { it.toDto() },
      alsoAmended = amendedLocations.map { it.toDto() },
    ).also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  @Transactional
  fun updateNonResidentialCellType(
    id: UUID,
    convertedCellType: ConvertedCellType,
    otherConvertedCellType: String? = null,
  ): LocationDTO {
    val nonResCellToUpdate = cellLocationRepository.findById(id)
      .orElseThrow { LocationNotFoundException(id.toString()) }

    if (nonResCellToUpdate.hasPendingCertificationApproval()) {
      throw PendingApprovalOnLocationCannotBeUpdatedException(nonResCellToUpdate.getKey())
    }
    if (!nonResCellToUpdate.isConvertedCell()) {
      throw LocationNotFoundException("${nonResCellToUpdate.getKey()} is not a non-residential cell")
    }

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = nonResCellToUpdate.prisonId,
      TransactionType.LOCATION_UPDATE,
      "Update cell type for ${nonResCellToUpdate.getKey()}",
    )

    nonResCellToUpdate.updateNonResidentialCellType(
      convertedCellType = convertedCellType,
      otherConvertedCellType = otherConvertedCellType,
      userOrSystemInContext = sharedLocationService.getUsername(),
      clock = clock,
      linkedTransaction = linkedTransaction,
    )

    sharedLocationService.trackLocationUpdate(nonResCellToUpdate, "Updated non-residential cell type")
    return nonResCellToUpdate.toDto().also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  @Transactional
  fun convertToNonResidentialCell(
    id: UUID,
    convertedCellType: ConvertedCellType,
    otherConvertedCellType: String? = null,
    reasonForChange: String? = null,
  ): LocationDTO {
    var locationToConvert = residentialLocationRepository.findById(id)
      .orElseThrow { LocationNotFoundException(id.toString()) }

    if (locationToConvert.hasPendingCertificationApproval()) {
      throw PendingApprovalOnLocationCannotBeUpdatedException(locationToConvert.getKey())
    }

    val certificationApprovalRequired = activePrisonService.isCertificationApprovalRequired(locationToConvert.prisonId)
    if (certificationApprovalRequired) {
      val cell = locationToConvert as? Cell ?: throw LocationNotFoundException(id.toString())
      return requestConversionApproval(cell, convertedCellType, otherConvertedCellType, reasonForChange)
    }

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = locationToConvert.prisonId,
      TransactionType.CELL_CONVERTION_TO_ROOM,
      "Converted Location to room ${locationToConvert.getKey()}",
    )

    if (locationToConvert.isNonResType()) {
      locationRepository.updateLocationType(locationToConvert.id!!, LocationType.CELL.name)
      locationRepository.updateResidentialHousingType(
        locationToConvert.id!!,
        ResidentialHousingType.OTHER_USE.name,
        AccommodationType.OTHER_NON_RESIDENTIAL.name,
      )
      entityManager.flush()
      entityManager.clear()
      locationToConvert = residentialLocationRepository.findById(id)
        .orElseThrow { LocationNotFoundException(id.toString()) }
    }

    checkForPrisonersInLocation(locationToConvert)

    if (locationToConvert is Cell) {
      locationToConvert.convertToNonResidentialCell(
        convertedCellType = convertedCellType,
        otherConvertedCellType = otherConvertedCellType,
        userOrSystemInContext = sharedLocationService.getUsername(),
        clock = clock,
        linkedTransaction = linkedTransaction,
      )
    } else {
      throw LocationNotFoundException(id.toString())
    }

    sharedLocationService.trackLocationUpdate(locationToConvert, "Converted Location to non-residential cell")
    return locationToConvert.toDto(includeParent = true).also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  /**
   * For prisons that require certification approval, converting a cell to a non-residential room cannot happen
   * immediately. Instead, the cell is temporarily deactivated (off cell certificate) and an approval request is
   * raised capturing the current cell state. The conversion itself is applied later if the request is approved
   * (see [ApprovalDecisionService]). On reject/withdrawal the cell remains temporarily inactive.
   */
  private fun requestConversionApproval(
    cell: Cell,
    convertedCellType: ConvertedCellType,
    otherConvertedCellType: String?,
    reasonForChange: String?,
  ): LocationDTO {
    if (reasonForChange.isNullOrBlank()) {
      throw ApprovalRequestRequiresReasonForChangeException(cell.getKey())
    }

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = cell.prisonId,
      TransactionType.CELL_CONVERTION_TO_ROOM,
      "Requesting approval to convert ${cell.getKey()} to a non-residential room",
    )

    // The cell is about to be temporarily deactivated, which is not allowed while prisoners are present.
    checkForPrisonersInLocation(cell)

    val username = sharedLocationService.getUsername()

    val approvalRequest = cell.requestApprovalForConvertToNonResidentialCell(
      requestedDate = linkedTransaction.txStartTime,
      requestedBy = username,
      convertedCellType = convertedCellType,
      otherConvertedCellType = otherConvertedCellType,
      reasonForChange = reasonForChange,
    )

    // Reflect the loss of working capacity on the snapshot (current values from the live certificate, new = 0)
    // so the approval request shows the capacity being removed, exactly as a temporary deactivation does.
    val locationHierarchy = approvalRequest.getTopLevelLocation() ?: throw LocationNotFoundException("No top level location")
    (listOf(locationHierarchy) + locationHierarchy.findSubLocations()).forEach { location ->
      cellCertificateRepository.findByPrisonIdAndPathHierarchy(cell.prisonId, location.pathHierarchy)?.let { currentCellCert ->
        location.currentWorkingCapacity = currentCellCert.workingCapacity
        location.currentMaxCapacity = currentCellCert.maxCapacity
        location.currentCertifiedNormalAccommodation = currentCellCert.certifiedNormalAccommodation
      }
      location.workingCapacity = 0
    }
    approvalRequest.refreshCapacities()

    cell.temporarilyDeactivate(
      deactivatedReason = DeactivatedReason.CONVERT_CELL_TO_ROOM,
      deactivatedDate = now(clock),
      shortTermDeactivation = true,
      userOrSystemInContext = username,
      linkedTransaction = linkedTransaction,
    )

    locationRepository.saveAndFlush(cell)
    sharedLocationService.trackLocationUpdate(cell, "Requested approval to convert cell to non-residential room")
    return cell.toDto(includeParent = true).also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  @Transactional
  fun convertToCell(
    id: UUID,
    accommodationType: AllowedAccommodationTypeForConversion,
    specialistCellTypes: Set<SpecialistCellType>? = null,
    certifiedNormalAccommodation: Int? = null,
    maxCapacity: Int = 0,
    workingCapacity: Int = 0,
    usedForTypes: List<UsedForType>? = null,
    cellMark: String? = null,
    inCellSanitation: Boolean? = null,
  ): LocationDTO {
    val locationToConvert = residentialLocationRepository.findById(id)
      .orElseThrow { LocationNotFoundException(id.toString()) }

    if (locationToConvert.hasPendingCertificationApproval()) {
      throw PendingApprovalOnLocationCannotBeUpdatedException(locationToConvert.getKey())
    }

    val certificationApprovalRequired = activePrisonService.isCertificationApprovalRequired(locationToConvert.prisonId)
    if (certificationApprovalRequired) {
      val cell = locationToConvert as? Cell
      if (cell == null || !cell.isConvertedCell()) {
        throw LocationNotFoundException(id.toString())
      }
      return requestConvertToCellApproval(
        cell = cell,
        accommodationType = accommodationType,
        specialistCellTypes = specialistCellTypes,
        certifiedNormalAccommodation = certifiedNormalAccommodation,
        maxCapacity = maxCapacity,
        workingCapacity = workingCapacity,
        usedForTypes = usedForTypes,
        cellMark = cellMark,
        inCellSanitation = inCellSanitation,
      )
    }

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = locationToConvert.prisonId,
      TransactionType.ROOM_CONVERTION_TO_CELL,
      "Converted non-residential cell to residential cell ${locationToConvert.getKey()}",
    )

    if (locationToConvert is Cell && locationToConvert.isConvertedCell()) {
      locationToConvert.convertToCell(
        accommodationType = accommodationType,
        usedForTypes = usedForTypes,
        specialistCellTypes = specialistCellTypes,
        certifiedNormalAccommodation = certifiedNormalAccommodation,
        maxCapacity = maxCapacity,
        workingCapacity = workingCapacity,
        cellMark = cellMark,
        inCellSanitation = inCellSanitation,
        userOrSystemInContext = sharedLocationService.getUsername(),
        clock = clock,
        linkedTransaction = linkedTransaction,
      )
    } else {
      throw LocationNotFoundException(id.toString())
    }

    sharedLocationService.trackLocationUpdate(locationToConvert, "Converted non-residential cell to residential cell")
    return locationToConvert.toDto(includeParent = true).also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  /**
   * For prisons that require certification approval, converting a non-residential room back to a cell cannot
   * happen immediately. The room stays as a non-residential room (it is not changed) but becomes locked with a
   * pending approval request capturing the cell to be re-created. The conversion is applied later if the request
   * is approved (see [ApprovalDecisionService]). On reject/withdrawal the location remains a non-residential room.
   */
  private fun requestConvertToCellApproval(
    cell: Cell,
    accommodationType: AllowedAccommodationTypeForConversion,
    specialistCellTypes: Set<SpecialistCellType>?,
    certifiedNormalAccommodation: Int?,
    maxCapacity: Int,
    workingCapacity: Int,
    usedForTypes: List<UsedForType>?,
    cellMark: String? = null,
    inCellSanitation: Boolean? = null,
  ): LocationDTO {
    // CNA defaults to the working capacity when not supplied, matching Cell.applyConvertToCell.
    val cna = certifiedNormalAccommodation ?: workingCapacity
    // Fail fast on invalid capacity rather than letting it surface only when the request is approved.
    validateCapacity(
      locationKey = cell.getKey(),
      certifiedNormalAccommodation = cna,
      workingCapacity = workingCapacity,
      maxCapacity = maxCapacity,
      accommodationType = accommodationType.mapsTo,
      specialistCellTypes = specialistCellTypes ?: emptySet(),
    )

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      prisonId = cell.prisonId,
      TransactionType.ROOM_CONVERTION_TO_CELL,
      "Requesting approval to convert ${cell.getKey()} back to a cell",
    )

    val username = sharedLocationService.getUsername()

    val approvalRequest = cell.requestApprovalForConvertToCell(
      requestedDate = linkedTransaction.txStartTime,
      requestedBy = username,
      accommodationType = accommodationType.mapsTo,
      specialistCellTypes = specialistCellTypes,
      certifiedNormalAccommodation = cna,
      maxCapacity = maxCapacity,
      workingCapacity = workingCapacity,
      usedForTypes = usedForTypes,
      cellMark = cellMark,
      inCellSanitation = inCellSanitation,
      reasonForChange = null,
    )

    // A converted room has no current capacity or specialist cell types, so the snapshot shows "None -> new".
    approvalRequest.getTopLevelLocation()?.let { topLocation ->
      topLocation.currentWorkingCapacity = 0
      topLocation.workingCapacity = workingCapacity
      topLocation.currentMaxCapacity = 0
      topLocation.maxCapacity = maxCapacity
      topLocation.currentCertifiedNormalAccommodation = 0
      topLocation.certifiedNormalAccommodation = cna
      topLocation.currentSpecialistCellTypes = null
      topLocation.specialistCellTypes = specialistCellTypes?.joinToString(",") { it.name }
    }
    approvalRequest.refreshCapacities()

    locationRepository.saveAndFlush(cell)
    sharedLocationService.trackLocationUpdate(cell, "Requested approval to convert non-residential room back to a cell")
    return cell.toDto(includeParent = true).also {
      linkedTransaction.txEndTime = now(clock)
    }
  }

  fun calculateMaxCapOfPrison(prisonId: String, includePendingOrDraft: Boolean = false): Int {
    val locations = residentialLocationRepository.findAllByPrisonIdAndParentIsNull(prisonId)
      .filter { !it.isPermanentlyDeactivated() }
      .filter { it.isLocationShownOnResidentialSummary() }

    return locations.sumOf { it.calcMaxCapacity(includePendingOrDraft = includePendingOrDraft) }
  }

  fun getResidentialLocations(
    prisonId: String,
    parentLocationId: UUID? = null,
    parentPathHierarchy: String? = null,
  ): ResidentialSummary {
    val currentLocation =
      if (parentLocationId != null) {
        residentialLocationRepository.findById(parentLocationId).getOrNull()
          ?: throw LocationNotFoundException(parentLocationId.toString())
      } else if (parentPathHierarchy != null) {
        residentialLocationRepository.findOneByPrisonIdAndPathHierarchy(prisonId, parentPathHierarchy)
          ?: throw LocationNotFoundException("$prisonId-$parentPathHierarchy")
      } else {
        null
      }

    val id = currentLocation?.id
    val locations = (
      if (id != null) {
        residentialLocationRepository.findAllByPrisonIdAndParentId(prisonId, id)
      } else {
        residentialLocationRepository.findAllByPrisonIdAndParentIsNull(prisonId)
      }
      )
      .filter { !it.isPermanentlyDeactivated() }
      .filter { it.isLocationShownOnResidentialSummary() }
      .map {
        it.toDto(
          countInactiveCells = true,
          countCells = true,
        )
      }
      .sortedWith(NaturalOrderComparator())

    val subLocationTypes =
      calculateSubLocationDescription(locations) ?: currentLocation?.getNextLevelTypeWithinStructure()?.getPlural()
        ?: currentLocation?.getDefaultNextLevel()?.getPlural() ?: "Wings"
    return ResidentialSummary(
      topLevelLocationType = currentLocation?.let { it.getHierarchy()[0].type.getPlural() } ?: "Wings",
      prisonSummary = if (id == null) {
        val prisonDetails = prisonService.lookupPrisonDetails(prisonId)

        PrisonSummary(
          prisonName = prisonDetails?.prisonName ?: prisonId,
          workingCapacity = locations.sumOf { it.capacity?.workingCapacity ?: 0 },
          maxCapacity = locations.sumOf { it.capacity?.maxCapacity ?: 0 },
          numberOfCellLocations = locations.sumOf { it.numberOfCellLocations ?: 0 },
          signedOperationalCapacity = signedOperationCapacityRepository.findByPrisonId(prisonId)?.signedOperationCapacity
            ?: 0,
          currentCertificate = cellCertificateRepository.findByPrisonIdAndCurrentIsTrue(prisonId)?.toDto(showLocations = false),
        )
      } else {
        null
      },
      locationHierarchy = currentLocation?.getHierarchy(),
      parentLocation = currentLocation?.toDto(
        countInactiveCells = true,
        useHistoryForUpdate = true,
        countCells = true,
        cellCertificateLocation = getCurrentCellCertificateForLocation(currentLocation),
      ),
      subLocations = locations,
      subLocationName = subLocationTypes,
      wingStructure = currentLocation?.findTopLevelResidentialLocation()?.getStructure(),
    )
  }

  private fun getCurrentCellCertificateForLocation(currentLocation: ResidentialLocation): CellCertificateLocation? = cellCertificateRepository.findByPrisonIdAndPathHierarchy(
    currentLocation.prisonId,
    currentLocation.getPathHierarchy(),
  )

  private fun calculateSubLocationDescription(locations: List<LocationDTO>): String? {
    if (locations.isEmpty()) return null
    val mostCommonType = mostCommon(locations.map { it.locationType })
    return mostCommonType?.getPlural()
  }

  fun <T> mostCommon(list: List<T>): T? = list.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

  fun getArchivedLocations(prisonId: String): List<LocationDTO> = residentialLocationRepository.findAllByPrisonIdAndArchivedIsTrue(prisonId).map { it.toDto() }
    .sortedWith(NaturalOrderComparator())

  fun getResidentialInactiveLocations(prisonId: String, parentLocationId: UUID?): List<LocationDTO> {
    val startLocation = parentLocationId?.let {
      residentialLocationRepository.findById(parentLocationId).getOrNull() ?: throw LocationNotFoundException(
        parentLocationId.toString(),
      )
    }

    val cells = (startLocation?.cellLocations() ?: cellLocationRepository.findAllByPrisonIdAndStatus(prisonId, LocationStatus.INACTIVE))
      .filter { it.isTemporarilyDeactivated() }

    return cells
      .map { it.toDto() }
      .sortedWith(NaturalOrderComparator())
  }

  private fun checkForPrisonersInLocation(location: Location) {
    val locationsWithPrisoners = prisonerLocationService.prisonersInLocations(location).groupBy { it.cellLocation!! }
    if (locationsWithPrisoners.isNotEmpty()) {
      location.cellLocations().forEach {
        if (!locationsWithPrisoners[it.getPathHierarchy()].isNullOrEmpty()) {
          throw LocationContainsPrisonersException(locationsWithPrisoners)
        }
      }
    }
  }

  fun getCellsWithCapacity(
    prisonId: String,
    locationId: UUID? = null,
    groupName: String? = null,
    specialistCellType: SpecialistCellType? = null,
    includePrisonerInformation: Boolean = false,
  ): List<CellWithSpecialistCellTypes> {
    val cellsToFilter = if (locationId != null) {
      residentialLocationRepository.findOneByPrisonIdAndId(prisonId, locationId)?.cellLocations()
        ?: throw LocationNotFoundException(locationId.toString())
    } else {
      cellLocationRepository.findAllByPrisonIdAndStatus(prisonId, LocationStatus.ACTIVE)
    }

    val cellsWithCapacity = cellsInGroup(
      prisonId = prisonId,
      groupName = groupName,
      cellsToFilter = cellsToFilter,
    )
      .filter { cell -> cell.isActiveAndAllParentsActive() && cell.isCertified() }
      .filter { cell ->
        specialistCellType == null || specialistCellType in cell.specialistCellTypes.map { it.specialistCellType }
      }
    val mapOfOccupancy = prisonerLocationService.prisonersInLocations(prisonId, cellsWithCapacity)
      .groupBy { it.cellLocation }

    return cellsWithCapacity.map { cell ->
      CellWithSpecialistCellTypes(
        id = cell.id!!,
        prisonId = cell.prisonId,
        pathHierarchy = cell.getPathHierarchy(),
        maxCapacity = cell.getMaxCapacity() ?: 0,
        workingCapacity = cell.getCurrentlyHeldWorkingCapacity() ?: 0,
        localName = cell.localName,
        specialistCellTypes = cell.specialistCellTypes.map {
          CellWithSpecialistCellTypes.CellType(
            it.specialistCellType,
            it.specialistCellType.description,
          )
        },
        legacyAttributes = cell.attributes.filter { it.attributeType == ResidentialAttributeType.LOCATION_ATTRIBUTE }
          .map {
            CellWithSpecialistCellTypes.ResidentialLocationAttribute(
              it.attributeValue,
              it.attributeValue.description,
            )
          },
        noOfOccupants = mapOfOccupancy[cell.getPathHierarchy()]?.size ?: 0,
        prisonersInCell = if (includePrisonerInformation) {
          mapOfOccupancy[cell.getPathHierarchy()]
        } else {
          null
        },
      )
    }.filter {
      it.hasSpace()
    }.sortedBy { it.pathHierarchy }
  }

  fun getCellAttributes(id: UUID): List<CellAttributes> {
    val cell = cellLocationRepository.findById(id).getOrNull()
      ?: throw LocationNotFoundException(id.toString())

    return if (activePrisonService.isActivePrison(cell.prisonId)) {
      cell.specialistCellTypes
        .map {
          CellAttributes(
            it.specialistCellType,
            it.specialistCellType.description,
          )
        }
    } else {
      cell.attributes.filter { it.attributeType == ResidentialAttributeType.LOCATION_ATTRIBUTE }
        .map {
          CellAttributes(
            it.attributeValue,
            it.attributeValue.description,
          )
        }
    }
  }

  fun getUsedForTypesForPrison(prisonId: String): List<UsedForType> {
    val prisonDetails = prisonService.lookupPrisonDetails(prisonId)
    return UsedForType.entries.filter { it.isStandard() || (true == prisonDetails?.female && it.femaleOnly) || (true == prisonDetails?.lthse && it.secureEstateOnly) }
  }

  fun findAllByPrisonIdTopParentAndCellMark(
    prisonId: String,
    cellMark: String,
    parentLocationId: UUID? = null,
  ): List<LocationDTO> {
    val foundLocations = parentLocationId?.let {
      cellLocationRepository.findAllByPrisonIdAndParentIdAndCellMark(
        prisonId = prisonId,
        parentId = parentLocationId,
        cellMark = cellMark,
      )
    } ?: cellLocationRepository.findAllByPrisonIdAndCellMark(prisonId = prisonId, cellMark = cellMark)
    return foundLocations.filter { !it.isPermanentlyDeactivated() }.map { it.toDto() }
  }

  fun findAllByPrisonIdTopParentAndLocalName(
    prisonId: String,
    localName: String,
    parentLocationId: UUID? = null,
  ): List<LocationDTO> {
    val tidiedLocalName = localName.tidyLocalName() ?: localName
    val foundLocations =
      parentLocationId?.let {
        residentialLocationRepository.findAllByPrisonIdAndParentIdAndLocalName(
          prisonId = prisonId,
          parentId = parentLocationId,
          localName = tidiedLocalName,
        )
      } ?: residentialLocationRepository.findAllByPrisonIdAndParentIsNullAndLocalName(
        prisonId = prisonId,
        localName = tidiedLocalName,
      )

    return foundLocations
      .filter { !it.isPermanentlyDeactivated() }
      .map { it.toDto() }
  }

  fun findByPrisonIdTopParentAndLocalName(
    prisonId: String,
    localName: String,
    parentLocationId: UUID? = null,
  ): LocationDTO = findAllByPrisonIdTopParentAndLocalName(
    prisonId = prisonId,
    localName = localName,
    parentLocationId = parentLocationId,
  ).firstOrNull() ?: throw LocationNotFoundException("$prisonId-$parentLocationId-$localName")
}

fun buildEventsToPublishOnUpdate(results: UpdateLocationResult): () -> Map<InternalLocationDomainEventType, List<LocationDTO>> {
  val locationsChanged = if (results.otherParentLocationChanged != null) {
    listOf(results.location, results.otherParentLocationChanged)
  } else {
    listOf(results.location)
  }

  return {
    mapOf(
      InternalLocationDomainEventType.LOCATION_AMENDED to locationsChanged,
    )
  }
}

@Schema(description = "Residential Summary")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ResidentialSummary(
  @param:Schema(description = "Prison summary for top level view", required = false)
  val prisonSummary: PrisonSummary? = null,
  @param:Schema(description = "The top level type of locations", required = true, example = "Wings")
  val topLevelLocationType: String,
  @param:Schema(
    description = "The description of the type of sub locations most common",
    required = false,
    examples = ["Wings", "Landings", "Spurs", "Cells"],
  )
  val subLocationName: String? = null,
  @param:Schema(description = "The structure of the wing", required = false)
  val wingStructure: List<ResidentialStructuralType>? = null,
  @param:Schema(description = "Parent locations, top to bottom", required = true)
  val locationHierarchy: List<LocationSummary>? = null,
  @param:Schema(description = "The current parent location (e.g Wing or Landing) details")
  val parentLocation: LocationDTO? = null,
  @param:Schema(description = "All residential locations under this parent")
  val subLocations: List<LocationDTO>,
)

@Schema(description = "Prison Summary Information")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class PrisonSummary(
  @param:Schema(description = "Prison name")
  val prisonName: String,
  @param:Schema(description = "Prison working capacity")
  val workingCapacity: Int,
  @param:Schema(description = "Prison signed operational capacity")
  val signedOperationalCapacity: Int,
  @param:Schema(description = "Prison max capacity")
  val maxCapacity: Int,
  @param:Schema(description = "Total number of non-structural locations  e.g. cells and rooms")
  val numberOfCellLocations: Int,
  @param:Schema(description = "Current approved certificate")
  val currentCertificate: CellCertificateDto? = null,
)

data class UpdatedSummary(
  val codeChanged: Boolean = false,
  val oldParent: Location? = null,
  val parentChanged: Boolean = false,
  val pathsBefore: List<Pair<Location, String>> = emptyList(),
)

data class UpdateLocationResult(
  val location: LocationDTO,
  val otherParentLocationChanged: LocationDTO? = null,
)

data class CapacityUpdateResult(
  val updatedLocations: LocationChangeResult,
  val audit: Map<String, List<CapacityChanges>>,
)

@Schema(description = "Capacity change audit")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class CapacityChanges(
  @param:Schema(description = "Location reference", example = "MDI-1-1-001")
  val key: String,
  @param:Schema(description = "textual description of the changes", example = "Working capacity from 2 ==> 1")
  val message: String,
  @param:Schema(description = "Attribute changed in the update", example = "workingCapacity")
  val type: String? = null,
  @param:Schema(description = "Old value of this attribute", example = "2")
  val previousValue: Int? = null,
  @param:Schema(description = "New value of this attribute", example = "1")
  val newValue: Int? = null,
)
