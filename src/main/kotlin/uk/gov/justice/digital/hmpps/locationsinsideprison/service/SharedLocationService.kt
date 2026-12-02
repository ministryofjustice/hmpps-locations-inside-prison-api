package uk.gov.justice.digital.hmpps.locationsinsideprison.service

import com.microsoft.applicationinsights.TelemetryClient
import jakarta.validation.ValidationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.locationsinsideprison.SYSTEM_USERNAME
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PatchLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LinkedTransaction
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.Location
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LocationAttribute
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.TransactionType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.LinkedTransactionRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.LocationRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationAlreadyExistsException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationNotFoundException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.PendingApprovalOnLocationCannotBeUpdatedException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.PermanentlyDeactivatedUpdateNotAllowedException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ReactivationDetail
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.LocationService.Companion.log
import uk.gov.justice.hmpps.kotlin.auth.HmppsAuthenticationHolder
import java.time.Clock
import java.time.LocalDateTime
import kotlin.jvm.optionals.getOrNull
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.Location as LocationDTO

@Service
@Transactional
class SharedLocationService(
  private val locationRepository: LocationRepository,
  private val linkedTransactionRepository: LinkedTransactionRepository,
  private val authenticationHolder: HmppsAuthenticationHolder,
  private val activePrisonService: ActivePrisonService,
  private val telemetryClient: TelemetryClient,
  private val clock: Clock,
) {

  fun getUsername() = authenticationHolder.username ?: SYSTEM_USERNAME

  fun createLinkedTransaction(prisonId: String, type: TransactionType, detail: String, transactionInvokedBy: String? = null): LinkedTransaction {
    val linkedTransaction = LinkedTransaction(
      prisonId = prisonId,
      transactionType = type,
      transactionDetail = detail,
      transactionInvokedBy = transactionInvokedBy ?: getUsername(),
      txStartTime = LocalDateTime.now(clock),
    )
    return linkedTransactionRepository.save(linkedTransaction).also {
      log.info("Created linked transaction: $it")
    }
  }

  fun patchLocation(
    location: Location,
    patchLocationRequest: PatchLocationRequest,
    linkedTransaction: LinkedTransaction,
  ): UpdateLocationResult {
    if (location.hasPendingCertificationApproval()) {
      throw PendingApprovalOnLocationCannotBeUpdatedException(location.getKey())
    }

    val approvalRequired = activePrisonService.isCertificationApprovalRequired(location.prisonId) && !location.isDraft()

    val (codeChanged, oldParent, parentChanged, pathsBefore) = updateCoreLocationDetails(location, patchLocationRequest, linkedTransaction)

    location.update(
      upsert = patchLocationRequest,
      userOrSystemInContext = getUsername(),
      clock = clock,
      linkedTransaction = linkedTransaction,
      approvalRequired = approvalRequired,
    )

    recordPathChanges(pathsBefore, linkedTransaction)

    return UpdateLocationResult(
      location.toDto(
        includeChildren = codeChanged || parentChanged,
        includeParent = parentChanged,
        includeNonResidential = false,
      ),
      if (parentChanged && oldParent != null) oldParent.toDto(includeParent = true) else null,
    )
  }

  /**
   * A new code or parent changes the full code (path) of the location and of every location below it. Record the old
   * and new path on each, so a location's history shows what it used to be called, for example M-A-B01 to M-B-001
   * (MAPA-548). The CODE and PARENT_LOCATION entries are not shown, as on their own they do not say this.
   */
  private fun recordPathChanges(pathsBefore: List<Pair<Location, String>>, linkedTransaction: LinkedTransaction) {
    val amendedDate = LocalDateTime.now(clock)
    pathsBefore.forEach { (location, oldPath) ->
      location.addHistory(
        LocationAttribute.LOCATION_PATH,
        oldPath,
        location.getPathHierarchy(),
        getUsername(),
        amendedDate,
        linkedTransaction,
      )
    }
  }

  fun updateCoreLocationDetails(
    locationToUpdate: Location,
    patchLocationRequest: PatchLocationRequest,
    linkedTransaction: LinkedTransaction,
  ): UpdatedSummary {
    if (locationToUpdate.isPermanentlyDeactivated()) {
      throw PermanentlyDeactivatedUpdateNotAllowedException(locationToUpdate.getKey())
    }

    val codeChanged = patchLocationRequest.code != null && patchLocationRequest.code != locationToUpdate.getLocationCode()
    val oldParent = locationToUpdate.getParent()
    val parentChanged = when {
      patchLocationRequest.removeParent == true ->
        patchLocationRequest.parentId == null && patchLocationRequest.parentLocationKey == null
      patchLocationRequest.parentId != null ->
        patchLocationRequest.parentId != oldParent?.id
      patchLocationRequest.parentLocationKey != null ->
        patchLocationRequest.parentLocationKey != oldParent?.getKey()
      else -> false
    }

    var pathsBefore: List<Pair<Location, String>> = emptyList()
    if (codeChanged || parentChanged) {
      val newCode = patchLocationRequest.code ?: locationToUpdate.getLocationCode()

      val theParent = when {
        patchLocationRequest.removeParent == true -> null
        patchLocationRequest.parentId != null -> locationRepository.findById(patchLocationRequest.parentId!!)
          .getOrNull() ?: throw LocationNotFoundException(patchLocationRequest.parentId.toString())
        patchLocationRequest.parentLocationKey != null -> locationRepository.findOneByKey(patchLocationRequest.parentLocationKey!!)
          ?: throw LocationNotFoundException(patchLocationRequest.parentLocationKey!!)
        else -> oldParent
      }

      checkParentValid(theParent, newCode, locationToUpdate.prisonId)

      // Taken before the parent or code changes, so the full code of each location can be recorded before and after
      pathsBefore = locationToUpdate.pathsOfThisAndBelow()

      if (parentChanged && theParent?.id == locationToUpdate.id) throw ValidationException("Cannot set parent to self")
      locationToUpdate.setParent(theParent)

      if (parentChanged) {
        locationToUpdate.addHistory(
          LocationAttribute.PARENT_LOCATION,
          oldParent?.id?.toString(),
          theParent?.id?.toString(),
          getUsername(),
          LocalDateTime.now(clock),
          linkedTransaction,
        )
      }
    }
    return UpdatedSummary(codeChanged = codeChanged, oldParent = oldParent, parentChanged = parentChanged, pathsBefore = pathsBefore)
  }

  fun reactivate(
    locationToReactivate: Location,
    locationsReactivated: MutableSet<Location>,
    amendedLocations: MutableSet<Location>,
    reactivationDetail: ReactivationDetail,
    linkedTransaction: LinkedTransaction,
    reactivatedBy: String = getUsername(),
  ) {
    locationToReactivate.reactivate(
      userOrSystemInContext = reactivatedBy,
      clock = clock,
      reactivatedLocations = locationsReactivated,
      amendedLocations = amendedLocations,
      maxCapacity = reactivationDetail.capacity?.maxCapacity,
      workingCapacity = reactivationDetail.capacity?.workingCapacity,
      certifiedNormalAccommodation = reactivationDetail.capacity?.certifiedNormalAccommodation,
      specialistCellTypes = reactivationDetail.specialistCellTypes,
      linkedTransaction = linkedTransaction,
    )

    if (reactivationDetail.cascadeReactivation) {
      locationToReactivate.findSubLocations().forEach { location ->
        location.reactivate(
          userOrSystemInContext = reactivatedBy,
          clock = clock,
          reactivatedLocations = locationsReactivated,
          amendedLocations = amendedLocations,
          linkedTransaction = linkedTransaction,
        )
      }
    }

    locationRepository.saveAll(locationsReactivated)
  }

  fun checkParentValid(
    parentLocation: Location?,
    code: String,
    prisonId: String,
  ) {
    val pathHierarchy = buildNewPathHierarchy(parentLocation, code)

    locationRepository.findOneByPrisonIdAndPathHierarchy(prisonId, pathHierarchy)
      ?.let { throw LocationAlreadyExistsException("$prisonId-$pathHierarchy") }
  }

  fun trackLocationUpdate(location: Location, trackDescription: String) {
    telemetryClient.trackEvent(
      trackDescription,
      mapOf(
        "id" to location.id!!.toString(),
        "prisonId" to location.prisonId,
        "path" to location.getPathHierarchy(),
      ),
      null,
    )
  }

  fun trackLocationUpdate(location: LocationDTO) {
    telemetryClient.trackEvent(
      "Updated Location",
      mapOf(
        "id" to location.id.toString(),
        "prisonId" to location.prisonId,
        "path" to location.pathHierarchy,
      ),
      null,
    )
  }

  private fun buildNewPathHierarchy(parentLocation: Location?, code: String) = if (parentLocation != null) {
    parentLocation.getPathHierarchy() + "-"
  } else {
    ""
  } + code
}
