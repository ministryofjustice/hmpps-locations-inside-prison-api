package uk.gov.justice.digital.hmpps.locationsinsideprison.service

import com.microsoft.applicationinsights.TelemetryClient
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.ApprovalResponse
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.ApproveCertificationRequestDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.Capacity
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CertificationApprovalRequestDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.RejectCertificationRequestDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.UnArchiveLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.WithdrawCertificationRequestDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.Cell
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LinkedTransaction
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.Location
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.TransactionType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.ApprovalRequestStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.CapacityChangeApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.CertificationApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.CertificationApprovalRequestLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.ConvertToCellApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.ConvertToNonResidentialCellApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.LocationCertificationApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.PermanentDeactivationApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.PrisonBaselineApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.ReactivationApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.SpecialistCellTypeChangeApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.CertificationApprovalRequestRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.ResidentialLocationRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.SignedOperationCapacityRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ApprovalRequestNotFoundException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ApprovalRequestNotInPendingStatusException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationDoesNotRequireApprovalException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationNotFoundException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ReactivationDetail
import java.time.Clock
import java.time.LocalDateTime
@Service
@Transactional
class ApprovalDecisionService(
  private val signedOperationCapacityRepository: SignedOperationCapacityRepository,
  private val certificationApprovalRequestRepository: CertificationApprovalRequestRepository,
  private val cellCertificateService: CellCertificateService,
  private val clock: Clock,
  private val telemetryClient: TelemetryClient,
  private val residentialLocationRepository: ResidentialLocationRepository,
  private val sharedLocationService: SharedLocationService,
  private val activePrisonService: ActivePrisonService,
  private val prisonerLocationService: PrisonerLocationService,
) {
  companion object {
    val log: Logger = LoggerFactory.getLogger(this::class.java)
  }

  fun approveCertificationRequest(approveCertificationRequest: ApproveCertificationRequestDto): ApprovalResponse {
    val approvalRequest = certificationApprovalRequestRepository.findById(approveCertificationRequest.approvalRequestReference)
      .orElseThrow { ApprovalRequestNotFoundException(approveCertificationRequest.approvalRequestReference) }

    if (approvalRequest.status != ApprovalRequestStatus.PENDING) {
      throw ApprovalRequestNotInPendingStatusException(approveCertificationRequest.approvalRequestReference)
    }

    val username = sharedLocationService.getUsername()
    val now = LocalDateTime.now(clock)
    val transactionInvokedBy = sharedLocationService.getUsername()
    val approvedLocation = (approvalRequest as? LocationCertificationApprovalRequest)?.location
    val wasDraft = approvedLocation?.isDraft() ?: false

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      type = TransactionType.APPROVE_CERTIFICATION_REQUEST,
      prisonId = approvalRequest.prisonId,
      detail = "Approval for approval request ${approveCertificationRequest.approvalRequestReference} for ${approvalRequest.prisonId} " + if (approvedLocation != null) "at ${approvedLocation.getKey()}" else "",
      transactionInvokedBy = transactionInvokedBy,
    )

    // some approvals change location data which need an event to be raised for synchronisation purposes
    val locationChanges = handleComplexApprovalProcesses(approvalRequest, linkedTransaction)

    approvalRequest.approve(
      approvedBy = username,
      approvedDate = now,
      linkedTransaction = linkedTransaction,
      clock = clock,
    )

    // Create the cell certificate
    val cellCertificate = cellCertificateService.createCellCertificate(
      approvalRequest = approvalRequest,
      approvedBy = transactionInvokedBy,
      approvedDate = now,
      signedOperationCapacity = signedOperationCapacityRepository.findByPrisonId(approvalRequest.prisonId)?.signedOperationCapacity
        ?: 0,
    )

    telemetryClient.trackEvent(
      "certification-approval-approved",
      mapOf(
        "approvalType" to approvalRequest.getApprovalType().toString(),
        "approvalRequestId" to approvalRequest.id.toString(),
        "prisonId" to approvalRequest.prisonId,
        "approvedBy" to transactionInvokedBy,
        "locationId" to approvedLocation?.id.toString(),
        "locationKey" to approvedLocation?.getKey(),
      ),
      null,
    )

    val locationKeySuffix = approvedLocation?.let { "at ${it.getKey()}" } ?: ""
    log.info(
      "Certification {} of {} {} APPROVED by {}",
      cellCertificate.id,
      approvalRequest.prisonId,
      locationKeySuffix,
      transactionInvokedBy,
    )

    return ApprovalResponse(
      approvalRequest = approvalRequest.toDto(cellCertificateId = cellCertificate.id),
      prisonId = approvalRequest.prisonId,
      newLocation = wasDraft,
      location = if (locationChanges != null) null else approvedLocation?.toDto(includeChildren = true, includeParent = true),
      locationChanges = locationChanges,
    ).also { linkedTransaction.txEndTime = LocalDateTime.now(clock) }
  }

  private fun handleComplexApprovalProcesses(
    approvalRequest: CertificationApprovalRequest,
    linkedTransaction: LinkedTransaction,
  ): LocationChangeResult? = when (approvalRequest) {
    is ReactivationApprovalRequest -> {
      handleReactivation(approvalRequest, linkedTransaction)
    }

    is CapacityChangeApprovalRequest -> {
      handleCapacityChange(approvalRequest, linkedTransaction)
    }

    is SpecialistCellTypeChangeApprovalRequest -> {
      handleSpecialistCellTypeChange(approvalRequest, linkedTransaction)
    }

    is ConvertToCellApprovalRequest -> {
      handleConvertToCell(approvalRequest, linkedTransaction)
    }

    is PermanentDeactivationApprovalRequest -> {
      handlePermanentDeactivation(approvalRequest, linkedTransaction)
    }

    is ConvertToNonResidentialCellApprovalRequest -> {
      handleConvertToNonResidentialCell(approvalRequest, linkedTransaction)
    }

    else -> {
      null
    }
  }

  private fun handleConvertToCell(
    approvalRequest: ConvertToCellApprovalRequest,
    linkedTransaction: LinkedTransaction,
  ): LocationChangeResult {
    val cell = approvalRequest.location as Cell
    // No prisoner check is needed: the location is a non-residential room, so it cannot contain prisoners.
    // Apply the conversion (guard-free, as the request is still PENDING) so the room becomes an active cell again.
    cell.applyConvertToCell(
      accommodationType = approvalRequest.accommodationType,
      usedForTypes = approvalRequest.getUsedForTypesFromPendingList(),
      specialistCellTypes = approvalRequest.getSpecialistCellTypesFromPendingList().toSet(),
      certifiedNormalAccommodation = approvalRequest.certifiedNormalAccommodation,
      maxCapacity = approvalRequest.maxCapacity,
      workingCapacity = approvalRequest.workingCapacity,
      cellMark = approvalRequest.cellMark,
      inCellSanitation = approvalRequest.inCellSanitation,
      userOrSystemInContext = approvalRequest.requestedBy,
      clock = clock,
      linkedTransaction = linkedTransaction,
    )

    return LocationChangeResult(auditType = AuditType.LOCATION_AMENDED, changed = listOf(cell.toDto(includeParent = true)))
  }

  private fun handlePermanentDeactivation(
    approvalRequest: PermanentDeactivationApprovalRequest,
    linkedTransaction: LinkedTransaction,
  ): LocationChangeResult {
    val location = approvalRequest.location
    location.permanentlyDeactivate(
      reason = approvalRequest.reasonForChange ?: "Permanent deactivation",
      deactivatedDate = LocalDateTime.now(clock),
      userOrSystemInContext = approvalRequest.requestedBy,
      clock = clock,
      linkedTransaction = linkedTransaction,
      bypassPendingApprovalCheck = true,
    )
    sharedLocationService.trackLocationUpdate(location, "Permanently deactivated location")
    return LocationChangeResult(auditType = AuditType.LOCATION_DEACTIVATED, changed = listOf(location.toDto(includeChildren = true, includeParent = true)))
  }

  private fun handleConvertToNonResidentialCell(
    approvalRequest: ConvertToNonResidentialCellApprovalRequest,
    linkedTransaction: LinkedTransaction,
  ): LocationChangeResult {
    val cell = approvalRequest.location as Cell
    // No prisoner check is needed: the cell was made temporarily inactive when the approval was requested, so it
    // cannot contain prisoners. Clear that temporary deactivation, then apply the conversion so the cell ends up
    // as an active non-residential converted cell.
    cell.clearTemporaryDeactivationForConversion(approvalRequest.requestedBy, linkedTransaction)
    cell.applyConversionToNonResidentialCell(
      convertedCellType = approvalRequest.convertedCellType,
      otherConvertedCellType = approvalRequest.otherConvertedCellType,
      userOrSystemInContext = approvalRequest.requestedBy,
      clock = clock,
      linkedTransaction = linkedTransaction,
    )

    return LocationChangeResult(auditType = AuditType.LOCATION_AMENDED, changed = listOf(cell.toDto(includeParent = true)))
  }

  private fun handleCapacityChange(
    approvalRequest: CapacityChangeApprovalRequest,
    linkedTransaction: LinkedTransaction,
  ): LocationChangeResult {
    // need to check that the new capacity values are not below the number of prisoners in the cell at this time.
    validateCapacityNotBelowOccupancy(
      approvalRequest.location,
      prisonerLocationService.prisonersInLocations(approvalRequest.location).size,
      approvalRequest.maxCapacity,
      approvalRequest.workingCapacity,
    )

    approvalRequest.location.setCapacity(
      maxCapacity = approvalRequest.maxCapacity,
      workingCapacity = approvalRequest.workingCapacity,
      certifiedNormalAccommodation = approvalRequest.certifiedNormalAccommodation,
      userOrSystemInContext = approvalRequest.requestedBy,
      amendedDate = linkedTransaction.txStartTime,
      linkedTransaction = linkedTransaction,
    )

    return LocationChangeResult(auditType = AuditType.LOCATION_AMENDED, changed = listOf(approvalRequest.location.toDto(includeParent = true)))
  }

  private fun handleSpecialistCellTypeChange(
    approvalRequest: SpecialistCellTypeChangeApprovalRequest,
    linkedTransaction: LinkedTransaction,
  ): LocationChangeResult {
    val cell = approvalRequest.location as Cell
    validateCapacityNotBelowOccupancy(
      cell,
      prisonerLocationService.prisonersInLocations(cell).size,
      approvalRequest.maxCapacity,
      approvalRequest.workingCapacity,
    )

    cell.updateSpecialistCellTypes(
      approvalRequest.getSpecialistCellTypesFromPendingList().toSet(),
      approvalRequest.requestedBy,
      clock,
      linkedTransaction,
    )

    cell.setCapacity(
      maxCapacity = approvalRequest.maxCapacity,
      workingCapacity = approvalRequest.workingCapacity,
      certifiedNormalAccommodation = approvalRequest.certifiedNormalAccommodation,
      userOrSystemInContext = approvalRequest.requestedBy,
      amendedDate = linkedTransaction.txStartTime,
      linkedTransaction = linkedTransaction,
    )

    return LocationChangeResult(auditType = AuditType.LOCATION_AMENDED, changed = listOf(cell.toDto(includeParent = true)))
  }

  private fun handleReactivation(
    approvalRequest: ReactivationApprovalRequest,
    linkedTransaction: LinkedTransaction,
  ): LocationChangeResult {
    val locationsReactivated = mutableSetOf<Location>()
    val amendedLocations = mutableSetOf<Location>()

    approvalRequest.getTopLevelLocation()?.findAllLeafLocations()?.forEach { approvalChangeLocation ->
      val locationToReactivate = residentialLocationRepository.findOneByPrisonIdAndPathHierarchy(
        approvalRequest.prisonId,
        approvalChangeLocation.pathHierarchy,
      ) ?: throw LocationNotFoundException(
        "Location not found for prison ${approvalRequest.prisonId} and path hierarchy ${approvalChangeLocation.pathHierarchy}",
      )

      buildReactivationDetail(approvalChangeLocation)?.let { reactivationDetail ->
        sharedLocationService.reactivate(
          locationToReactivate = locationToReactivate,
          locationsReactivated = locationsReactivated,
          amendedLocations = amendedLocations,
          reactivationDetail = reactivationDetail,
          linkedTransaction = linkedTransaction,
          reactivatedBy = approvalRequest.requestedBy,
        )
      }
    }

    locationsReactivated.forEach { sharedLocationService.trackLocationUpdate(it, "Re-activated Location") }
    return LocationChangeResult(
      auditType = AuditType.LOCATION_REACTIVATED,
      changed = locationsReactivated.map { it.toDto() },
      alsoAmended = amendedLocations.map { it.toDto() },
    )
  }

  private fun buildReactivationDetail(
    approvalChangeLocation: CertificationApprovalRequestLocation,
  ): ReactivationDetail? = if (approvalChangeLocation.reactivateThisLocation && approvalChangeLocation.convertedCellType != null) {
    // A room converted from a cell holds no capacity, so there is none to set. It is still included so that a landing
    // made up only of converted rooms comes back into use.
    ReactivationDetail()
  } else if (approvalChangeLocation.reactivateThisLocation) {
    ReactivationDetail(
      specialistCellTypes = approvalChangeLocation.getSpecialistCellTypesFromList()?.toSet(),
      capacity = Capacity(
        maxCapacity = approvalChangeLocation.maxCapacity ?: 0,
        workingCapacity = approvalChangeLocation.workingCapacity ?: 0,
        certifiedNormalAccommodation = approvalChangeLocation.certifiedNormalAccommodation,
      ),
    )
  } else {
    null
  }

  fun rejectCertificationRequest(rejectCertificationRequest: RejectCertificationRequestDto): ApprovalResponse {
    val approvalRequest = certificationApprovalRequestRepository.findById(rejectCertificationRequest.approvalRequestReference)
      .orElseThrow { ApprovalRequestNotFoundException(rejectCertificationRequest.approvalRequestReference) }

    if (approvalRequest.status != ApprovalRequestStatus.PENDING) {
      throw ApprovalRequestNotInPendingStatusException(rejectCertificationRequest.approvalRequestReference)
    }

    val now = LocalDateTime.now(clock)
    val transactionInvokedBy = sharedLocationService.getUsername()
    val location = (approvalRequest as? LocationCertificationApprovalRequest)?.location

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      type = TransactionType.REJECT_CERTIFICATION_REQUEST,
      prisonId = approvalRequest.prisonId,
      detail = "Rejection of approval request ${rejectCertificationRequest.approvalRequestReference} for ${approvalRequest.prisonId} " + if (location != null) "at ${location.getKey()}" else "",
      transactionInvokedBy = transactionInvokedBy,
    )
    val newLocation = location?.isDraft() ?: false
    approvalRequest.reject(
      rejectedBy = transactionInvokedBy,
      rejectedDate = now,
      linkedTransaction = linkedTransaction,
      comments = rejectCertificationRequest.comments,
    )
    location?.let { cellCertificateService.clearTemporaryMarkerWhereCertifiedAtZero(approvalRequest.prisonId, it.cellLocations()) }

    telemetryClient.trackEvent(
      "certification-approval-rejected",
      mapOf(
        "approvalType" to approvalRequest.getApprovalType().toString(),
        "approvalRequestId" to approvalRequest.id.toString(),
        "prisonId" to approvalRequest.prisonId,
        "locationId" to location?.id.toString(),
        "locationKey" to location?.getKey(),
        "rejectedBy" to transactionInvokedBy,
      ),
      null,
    )

    val locationKeySuffix = location?.let { "at ${it.getKey()}" } ?: ""
    log.info(
      "Certification of {} {} REJECTED by {}",
      approvalRequest.prisonId,
      locationKeySuffix,
      transactionInvokedBy,
    )
    return ApprovalResponse(
      approvalRequest = approvalRequest.toDto(),
      newLocation = newLocation,
      prisonId = approvalRequest.prisonId,
    ).also { linkedTransaction.txEndTime = LocalDateTime.now(clock) }
  }

  fun withdrawCertificationRequest(withdrawCertificationRequest: WithdrawCertificationRequestDto): ApprovalResponse {
    val approvalRequest = certificationApprovalRequestRepository.findById(withdrawCertificationRequest.approvalRequestReference)
      .orElseThrow { ApprovalRequestNotFoundException(withdrawCertificationRequest.approvalRequestReference) }

    if (approvalRequest.status != ApprovalRequestStatus.PENDING) {
      throw ApprovalRequestNotInPendingStatusException(withdrawCertificationRequest.approvalRequestReference)
    }

    val now = LocalDateTime.now(clock)
    val location = (approvalRequest as? LocationCertificationApprovalRequest)?.location
    val transactionInvokedBy = sharedLocationService.getUsername()
    val newLocation = location?.isDraft() ?: false

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      type = TransactionType.WITHDRAW_CERTIFICATION_REQUEST,
      prisonId = approvalRequest.prisonId,
      detail = "Withdrawal of approval request ${withdrawCertificationRequest.approvalRequestReference} for ${approvalRequest.prisonId} " + if (location != null) "at ${location.getKey()}" else "",
      transactionInvokedBy = transactionInvokedBy,
    )

    approvalRequest.withdraw(
      withdrawnBy = transactionInvokedBy,
      withdrawnDate = now,
      linkedTransaction = linkedTransaction,
      comments = withdrawCertificationRequest.comments,
    )
    location?.let { cellCertificateService.clearTemporaryMarkerWhereCertifiedAtZero(approvalRequest.prisonId, it.cellLocations()) }

    telemetryClient.trackEvent(
      "certification-approval-withdrawn",
      mapOf(
        "approvalType" to approvalRequest.getApprovalType().toString(),
        "approvalRequestId" to approvalRequest.id.toString(),
        "prisonId" to approvalRequest.prisonId,
        "locationId" to location?.id.toString(),
        "locationKey" to location?.getKey(),
        "withdrawnBy" to transactionInvokedBy,
      ),
      null,
    )

    val locationKeySuffix = location?.let { "at ${it.getKey()}" } ?: ""
    log.info(
      "Certification of {} {} WITHDRAWN by {}",
      approvalRequest.prisonId,
      locationKeySuffix,
      transactionInvokedBy,
    )

    return ApprovalResponse(
      approvalRequest = approvalRequest.toDto(),
      newLocation = newLocation,
      prisonId = approvalRequest.prisonId,
    ).also { linkedTransaction.txEndTime = LocalDateTime.now(clock) }
  }

  /**
   * Un-archives (restores) a residential location in a prison where certification approval is active. The restore
   * needs no human decision, but for audit it is recorded as an auto-approved [UnArchiveApprovalRequest] and the cell
   * certificate is regenerated (via [approveCertificationRequest]) so it once again shows the now-inactive location.
   * The location must already be moved out of ARCHIVED before the certificate is generated, since
   * [CellCertificateService.createCellCertificate] excludes permanently deactivated locations.
   */
  @Transactional
  fun unarchiveWithApproval(location: ResidentialLocation, request: UnArchiveLocationRequest) {
    val username = sharedLocationService.getUsername()
    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      type = TransactionType.REQUEST_CERTIFICATION_APPROVAL,
      prisonId = location.prisonId,
      detail = "Auto-approved un-archive of location ${location.getKey()}",
    )

    location.unarchive(
      deactivatedReason = request.deactivationReason,
      deactivationReasonDescription = request.deactivationReasonDescription,
      userOrSystemInContext = username,
      clock = clock,
      linkedTransaction = linkedTransaction,
    )

    val approvalRequest = certificationApprovalRequestRepository.save(
      location.requestApprovalForUnArchive(
        requestedBy = username,
        requestedDate = linkedTransaction.txStartTime,
        reasonForChange = request.reason,
      ),
    )

    approveCertificationRequest(ApproveCertificationRequestDto(approvalRequest.id!!))
      .also { linkedTransaction.txEndTime = LocalDateTime.now(clock) }
  }

  @Transactional
  fun baselinePrisonCertificate(prisonId: String): CertificationApprovalRequestDto {
    val approvalRequired = activePrisonService.isCertificationApprovalRequired(prisonId)
    if (!approvalRequired) {
      throw LocationDoesNotRequireApprovalException("Certification approval not required for prison $prisonId")
    }

    val linkedTransaction = sharedLocationService.createLinkedTransaction(
      type = TransactionType.CERTIFICATE_BASELINE,
      prisonId = prisonId,
      detail = "Baseline certificate for prison $prisonId",
    )

    val baselineRequest = certificationApprovalRequestRepository.save(
      PrisonBaselineApprovalRequest(
        prisonId = prisonId,
        requestedBy = linkedTransaction.transactionInvokedBy,
        requestedDate = linkedTransaction.txStartTime,
        reasonForChange = "Baseline certificate for prison $prisonId",
      ),
    )

    return approveCertificationRequest(ApproveCertificationRequestDto(baselineRequest.id!!)).approvalRequest
      .also { linkedTransaction.txEndTime = LocalDateTime.now(clock) }
  }
}
