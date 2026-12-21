package uk.gov.justice.digital.hmpps.locationsinsideprison.jpa

import jakarta.persistence.CascadeType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.NamedAttributeNode
import jakarta.persistence.NamedEntityGraph
import jakarta.persistence.NamedEntityGraphs
import jakarta.persistence.NamedSubgraph
import jakarta.persistence.OneToMany
import jakarta.persistence.OneToOne
import org.hibernate.Hibernate
import org.hibernate.annotations.SortNatural
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CellCertificateDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CellCertificateLocationDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.approvalrequest.CertificationApprovalRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.helper.GeneratedUuidV7
import java.time.LocalDateTime
import java.util.SortedSet
import java.util.UUID

@NamedEntityGraphs(
  value = [
    NamedEntityGraph(
      name = "cell.certificate.graph",
      attributeNodes = [
        NamedAttributeNode("locations", "cell.location.certificate.subgraph"),
        NamedAttributeNode("certificationApprovalRequest", subgraph = "approval.subgraph"),
      ],
      subgraphs = [
        NamedSubgraph(
          name = "cell.location.certificate.subgraph",
          attributeNodes = [
            NamedAttributeNode("subLocations"),
          ],
        ),
      ],
    ),
    // Lightweight graph for the certificate history list: fetch the one-to-one approval
    // request (to avoid an N+1 across the list) but NOT the location tree, which the list
    // does not render (showLocations = false).
    NamedEntityGraph(
      name = "cell.certificate.summary.graph",
      attributeNodes = [
        NamedAttributeNode("certificationApprovalRequest"),
      ],
    ),
  ],
)
@Entity
open class CellCertificate(
  @Id
  @GeneratedUuidV7
  @Column(name = "id", updatable = false, nullable = false)
  open val id: UUID? = null,

  @Column(nullable = false)
  private val prisonId: String,

  @Column(nullable = false)
  private val approvedBy: String,

  @Column(nullable = false)
  private val approvedDate: LocalDateTime,

  @OneToOne(fetch = FetchType.LAZY, cascade = [CascadeType.PERSIST, CascadeType.MERGE], optional = false)
  @JoinColumn(name = "certification_approval_request_id", nullable = false)
  private val certificationApprovalRequest: CertificationApprovalRequest,

  @Column(nullable = false)
  open var totalWorkingCapacity: Int = 0,

  @Column(nullable = false)
  open var totalMaxCapacity: Int = 0,

  @Column(nullable = false)
  open var totalCertifiedNormalAccommodation: Int = 0,

  @Column(nullable = false)
  open var signedOperationCapacity: Int = 0,

  @Column(nullable = false)
  private var current: Boolean = true,

  @SortNatural
  @OneToMany(fetch = FetchType.LAZY, cascade = [CascadeType.ALL], orphanRemoval = true)
  @JoinColumn(name = "cell_certificate_id", nullable = false)
  open var locations: SortedSet<CellCertificateLocation> = sortedSetOf(),
) {
  override fun toString(): String = "CellCertificate(prisonId='$prisonId', certificationApprovalRequest=$certificationApprovalRequest, current=$current)"

  fun findLocationInCertificate(pathHierarchy: String) = findAllLocations().firstOrNull { it.pathHierarchy == pathHierarchy }

  /**
   * The certified max capacity, working capacity and CNA of every location on this certificate that records all
   * three, keyed by path hierarchy. Reads the certificate once, unlike [findLocationInCertificate], which walks it
   * on every call. Includes wings and landings, whose values are totals - callers wanting cells must filter.
   */
  fun certifiedCapacitiesByPath(): Map<String, CertifiedCapacity> = findAllLocations().mapNotNull { location ->
    val maxCapacity = location.maxCapacity ?: return@mapNotNull null
    val workingCapacity = location.workingCapacity ?: return@mapNotNull null
    val certifiedNormalAccommodation = location.certifiedNormalAccommodation ?: return@mapNotNull null
    location.pathHierarchy to CertifiedCapacity(maxCapacity, workingCapacity, certifiedNormalAccommodation)
  }.toMap()

  private fun findAllLocations(): List<CellCertificateLocation> {
    val subLocations = mutableListOf<CellCertificateLocation>()

    fun traverse(location: CellCertificateLocation) {
      subLocations.add(location)
      for (childLocation in location.subLocations) {
        traverse(childLocation)
      }
    }

    locations.forEach { traverse(it) }
    return subLocations
  }

  fun markAsNotCurrent() {
    current = false
  }

  fun toDto(showLocations: Boolean = false): CellCertificateDto = CellCertificateDto(
    id = id!!,
    prisonId = prisonId,
    approvedBy = approvedBy,
    approvedDate = approvedDate,
    certificationApprovalRequestId = certificationApprovalRequest.id!!,
    totalWorkingCapacity = totalWorkingCapacity,
    totalMaxCapacity = totalMaxCapacity,
    totalCertifiedNormalAccommodation = totalCertifiedNormalAccommodation,
    signedOperationCapacity = signedOperationCapacity,
    current = current,
    approvedRequest = certificationApprovalRequest.toDto(),
    locations = if (showLocations) {
      locations.filter { it.level == 1 } // Only include top-level locations
        .map { it.toDto() }
    } else {
      null
    },
  )
}

/**
 * The certified capacity to record for a cell, supplied by a cell certificate upload rather than derived
 * from the cell's current state. Ingestion never forces a cell's working (or max) capacity, so the
 * certificate has to be told what the uploaded certificate said.
 */
data class CertifiedCapacity(
  val maxCapacity: Int,
  val workingCapacity: Int,
  val certifiedNormalAccommodation: Int,
)

@Entity
open class CellCertificateLocation(
  @Id
  @GeneratedUuidV7
  @Column(name = "id", updatable = false, nullable = false)
  open val id: UUID? = null,

  @Column(nullable = false)
  private val locationCode: String,

  @Column(nullable = true)
  private val cellMark: String? = null,

  @Column(nullable = true)
  open var localName: String? = null,

  @Column(nullable = false)
  val pathHierarchy: String,

  @Column(nullable = false)
  open val level: Int,

  @Column(nullable = true)
  open val certifiedNormalAccommodation: Int? = null,

  @Column(nullable = true)
  open val workingCapacity: Int? = null,

  @Column(nullable = true)
  open val maxCapacity: Int? = null,

  @Column(nullable = true)
  private val inCellSanitation: Boolean? = null,

  @Column(nullable = false)
  @Enumerated(EnumType.STRING)
  private val locationType: LocationType,

  open var specialistCellTypes: String? = null,

  open var usedForTypes: String? = null,

  private val accommodationTypes: String? = null,

  @Column(nullable = true)
  @Enumerated(EnumType.STRING)
  private val convertedCellType: ConvertedCellType? = null,

  @Column(nullable = true)
  private val otherConvertedCellType: String? = null,

  @OneToMany(fetch = FetchType.EAGER, cascade = [CascadeType.ALL], orphanRemoval = true)
  @JoinColumn(name = "parent_location_id")
  @SortNatural
  val subLocations: SortedSet<CellCertificateLocation> = sortedSetOf(),

) : Comparable<CellCertificateLocation> {

  companion object {
    private val COMPARATOR = compareBy<CellCertificateLocation>
      { it.pathHierarchy }
  }

  override fun compareTo(other: CellCertificateLocation) = COMPARATOR.compare(this, other)

  override fun hashCode(): Int = pathHierarchy.hashCode()

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other == null || Hibernate.getClass(this) != Hibernate.getClass(other)) return false

    other as CellCertificateLocation

    return pathHierarchy == other.pathHierarchy
  }

  fun toDto(traverseDown: Boolean = true): CellCertificateLocationDto = CellCertificateLocationDto(
    locationCode = locationCode,
    pathHierarchy = pathHierarchy,
    certifiedNormalAccommodation = certifiedNormalAccommodation,
    workingCapacity = workingCapacity,
    maxCapacity = maxCapacity,
    inCellSanitation = inCellSanitation,
    locationType = locationType,
    specialistCellTypes = getSpecialistCellTypesFromList(),
    accommodationTypes = getAccommodationTypesFromList(),
    usedFor = getUsedForTypesFromList(),
    localName = localName,
    cellMark = cellMark,
    level = level,
    convertedCellType = convertedCellType,
    otherConvertedCellType = otherConvertedCellType,
    subLocations = if (traverseDown)subLocations.map { it.toDto() } else null,
  )

  private fun getSpecialistCellTypesFromList(): List<SpecialistCellType>? = specialistCellTypes?.split(",")?.map { SpecialistCellType.valueOf(it.trim()) }

  private fun getUsedForTypesFromList(): List<UsedForType>? = usedForTypes?.split(",")?.map { UsedForType.valueOf(it.trim()) }

  private fun getAccommodationTypesFromList(): List<AccommodationType>? = accommodationTypes?.split(",")?.map { AccommodationType.valueOf(it.trim()) }

  /** A room converted from a cell holds no capacity, so its row is left out of every total (see [Cell.countsTowardsCapacity]). */
  open fun countsTowardsCapacity() = convertedCellType == null

  /** Copies this row onto a new certificate. [newTotals] replaces the capacities of a wing or landing. */
  fun clone(
    subLocations: SortedSet<CellCertificateLocation>,
    newTotals: CertifiedCapacity? = null,
  ): CellCertificateLocation = CellCertificateLocation(
    pathHierarchy = pathHierarchy,
    locationCode = locationCode,
    locationType = locationType,
    cellMark = cellMark,
    localName = localName,
    level = level,
    certifiedNormalAccommodation = newTotals?.certifiedNormalAccommodation ?: certifiedNormalAccommodation,
    workingCapacity = newTotals?.workingCapacity ?: workingCapacity,
    maxCapacity = newTotals?.maxCapacity ?: maxCapacity,
    inCellSanitation = inCellSanitation,
    specialistCellTypes = specialistCellTypes,
    accommodationTypes = accommodationTypes,
    usedForTypes = usedForTypes,
    convertedCellType = convertedCellType,
    otherConvertedCellType = otherConvertedCellType,
    subLocations = subLocations,
  )
}

/** The total certified capacity of these certificate rows. */
fun Collection<CellCertificateLocation>.totalCertifiedCapacity(): CertifiedCapacity = filter { it.countsTowardsCapacity() }.let { rows ->
  CertifiedCapacity(
    maxCapacity = rows.sumOf { it.maxCapacity ?: 0 },
    workingCapacity = rows.sumOf { it.workingCapacity ?: 0 },
    certifiedNormalAccommodation = rows.sumOf { it.certifiedNormalAccommodation ?: 0 },
  )
}
