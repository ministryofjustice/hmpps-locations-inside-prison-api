package uk.gov.justice.digital.hmpps.locationsinsideprison.service

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.media.Schema
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.AccommodationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.Cell
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.Location
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.LocationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.VirtualLocationCode
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.VirtualResidentialLocation
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.getReceptionLocationCodes
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.CellLocationRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.repository.LocationRepository
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.CapacityException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ErrorCode
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationNotFoundException
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.ReceptionOccupancy
import java.util.*
import kotlin.jvm.optionals.getOrNull

@Service
@Transactional(readOnly = true)
class PrisonerLocationService(
  private val cellLocationRepository: CellLocationRepository,
  private val locationRepository: LocationRepository,
  private val prisonerSearchService: PrisonerSearchService,
) {
  companion object {
    val log: Logger = LoggerFactory.getLogger(this::class.java)
  }
  fun prisonersInPrison(prisonId: String): List<PrisonerLocation> {
    val locations = cellLocationRepository.findAllByPrisonIdAndStatus(prisonId, LocationStatus.ACTIVE)
    return getPrisonersAndMap(prisonersInLocations(prisonId, locations.filter { !it.isPermanentlyDeactivated() }))
  }

  fun prisonersInPrisonAllLocations(prisonId: String): List<Prisoner> = prisonerSearchService.getPrisonersInPrison(prisonId)

  /**
   * Where one prisoner is now (MAPA-549). Prisoner Search says which prison and cell; the location itself comes from
   * here. Reception, court, temporary absence and cell swap are virtual locations, so they resolve like any other.
   *
   * A prisoner with no cell (released, prisonId OUT, or being transferred, TRN) has no location here, and nor does one
   * whose cell is not found, so the location fields are left empty rather than failing: the caller still gets the
   * prison and cell Prisoner Search holds.
   *
   * Not run in a transaction, so no database connection is held while waiting for Prisoner Search.
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  fun prisonerCurrentLocation(prisonerNumber: String): PrisonerCurrentLocation {
    val prisoner = prisonerSearchService.getPrisonerCellLocation(prisonerNumber)
      ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "Prisoner $prisonerNumber not found")

    val location = if (!prisoner.prisonId.isNullOrBlank() && !prisoner.cellLocation.isNullOrBlank()) {
      locationRepository.findOneByPrisonIdAndPathHierarchy(prisoner.prisonId, prisoner.cellLocation).also {
        if (it == null) log.info("Prisoner {} is in {} {}, which is not a known location", prisonerNumber, prisoner.prisonId, prisoner.cellLocation)
      }
    } else {
      null
    }

    return PrisonerCurrentLocation(
      prisonerNumber = prisoner.prisonerNumber,
      prisonId = prisoner.prisonId,
      inOutStatus = prisoner.inOutStatus,
      cellLocation = prisoner.cellLocation,
      locationId = location?.id,
      locationKey = location?.getKey(),
      locationType = location?.getDerivedLocationType(),
    )
  }

  fun prisonersInLocations(key: String): List<PrisonerLocation> {
    val location = locationRepository.findOneByKey(key)
      ?: throw LocationNotFoundException("Location $key not found")

    return getPrisonersAndMap(prisonersInLocations(location.prisonId, location.occupiableLocations()))
  }

  fun prisonersInLocations(id: UUID): List<PrisonerLocation> {
    val location = locationRepository.findById(id).getOrNull()
      ?: throw LocationNotFoundException("Location $id not found")

    return getPrisonersAndMap(prisonersInLocations(location.prisonId, location.occupiableLocations()))
  }

  fun prisonersInLocations(location: Location): List<Prisoner> = prisonersInLocations(location.prisonId, location.cellLocations())

  fun prisonersInLocations(prisonId: String, locations: List<ResidentialLocation>): List<Prisoner> {
    val locationsToCheck = locations.map { it.getPathHierarchy() }.sorted()
    return if (locationsToCheck.isNotEmpty()) {
      prisonerSearchService.findPrisonersInLocations(prisonId, locationsToCheck)
    } else {
      listOf()
    }
  }

  /**
   * Whether reception has room, and who is in reception (MAPA-311).
   *
   * Capacity, occupancy and space are for RECP only: it is the location people are moved into, and the only one
   * prison-api's receptionsWithCapacity ever checked, so counting anywhere else would make reception look fuller than
   * it is. The list of prisoners is wider - everyone IN at RECP, COURT or TAP ([getReceptionLocationCodes]), the same
   * set the establishment roll counts as in reception. CSWAP is not reception and is left out.
   *
   * A prison with no RECP location reports no capacity and no space, which is what prison-api's empty list meant. An
   * inactive RECP reports no space.
   */
  fun receptionOccupancy(prisonId: String): ReceptionOccupancy {
    val reception = locationRepository.findOneByKey("$prisonId-${VirtualLocationCode.RECP.name}") as? VirtualResidentialLocation
    val prisoners = prisonerSearchService.findPrisonersInLocations(prisonId, getReceptionLocationCodes())
      .filter { it.inOutStatus == "IN" }
      .sortedWith(compareBy({ it.cellLocation }, { it.lastName }, { it.firstName }))

    return ReceptionOccupancy(
      id = reception?.id,
      prisonId = prisonId,
      pathHierarchy = VirtualLocationCode.RECP.name,
      maxCapacity = reception?.getMaxCapacity() ?: 0,
      workingCapacity = reception?.getWorkingCapacity() ?: 0,
      active = reception?.isActiveAndAllParentsActive() ?: false,
      noOfOccupants = prisoners.count { it.cellLocation == VirtualLocationCode.RECP.name },
      prisoners = prisoners,
    )
  }

  private fun getPrisonersAndMap(prisonerLocations: List<Prisoner>) = prisonerLocations
    .filter { it.cellLocation != null }
    .groupBy { it.cellLocation }
    .map {
      PrisonerLocation(
        cellLocation = it.key!!,
        prisoners = it.value,
      )
    }.sortedBy { it.cellLocation }
}

/**
 * Enforces that a capacity change does not drop a cell's certified capacity below the number of prisoners
 * currently held there. Max capacity is always checked. Working capacity is additionally checked for NORMAL
 * ACCOMMODATION cells only - segregation/healthcare/other cells may legitimately have a working capacity of 0
 * even while occupied, so only their max capacity is constrained.
 *
 * Deliberately a plain function (not a method on the @Transactional [PrisonerLocationService]) so that throwing
 * does not mark a participating transaction rollback-only: callers obtain [currentOccupancy] via the read-only
 * service and then call this, which lets the cell certificate upload mark an individual row as failed without
 * rolling back its per-row transaction, while the synchronous paths still roll back as intended.
 */
fun validateCapacityNotBelowOccupancy(location: Location, currentOccupancy: Int, newMaxCapacity: Int, newWorkingCapacity: Int) {
  if (newMaxCapacity < currentOccupancy) {
    throw CapacityException(
      location.getKey(),
      "Max capacity ($newMaxCapacity) cannot be decreased below current cell occupancy ($currentOccupancy)",
      ErrorCode.MaxCapacityCannotBeBelowOccupancyLevel,
    )
  }
  if (location is Cell && location.accommodationType == AccommodationType.NORMAL_ACCOMMODATION && newWorkingCapacity < currentOccupancy) {
    throw CapacityException(
      location.getKey(),
      "Working capacity ($newWorkingCapacity) cannot be decreased below current cell occupancy ($currentOccupancy)",
      ErrorCode.WorkingCapacityCannotBeBelowOccupancyLevel,
    )
  }
}

@Schema(description = "Prisoner Location Information")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class PrisonerLocation(
  @param:Schema(description = "Cell location of the prisoner", example = "1-1-001", required = true)
  val cellLocation: String,
  @param:Schema(description = "list of prisoners in the cell", required = true)
  val prisoners: List<Prisoner>,
)

@Schema(description = "Where a prisoner is now")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class PrisonerCurrentLocation(
  @param:Schema(description = "Prisoner number", example = "A1234AA", required = true)
  val prisonerNumber: String,
  @param:Schema(description = "Prison the prisoner is in, as held by Prisoner Search. OUT if released, TRN if being transferred", example = "BWI", required = false)
  val prisonId: String?,
  @param:Schema(description = "Whether the prisoner is in the prison or out, for example at court", example = "IN", required = false)
  val inOutStatus: String? = null,
  @param:Schema(description = "Cell location as held by Prisoner Search, without the prison", example = "B-A1-104", required = false)
  val cellLocation: String? = null,
  @param:Schema(description = "ID of the location. Not returned if the location is not found", example = "de91dfa7-821f-4552-a427-bf2f32eafeb0", required = false)
  val locationId: UUID? = null,
  @param:Schema(description = "Full location key, including the prison. Not returned if the location is not found", example = "BWI-B-A1-104", required = false)
  val locationKey: String? = null,
  @param:Schema(description = "Type of location. Reception, court, temporary absence and cell swap are usually AREA. Not returned if the location is not found", example = "CELL", required = false)
  val locationType: LocationType? = null,
)
