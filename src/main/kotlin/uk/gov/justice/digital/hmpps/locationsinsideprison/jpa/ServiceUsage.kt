package uk.gov.justice.digital.hmpps.locationsinsideprison.jpa

import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.ManyToOne
import org.hibernate.Hibernate
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.ServiceUsingLocationDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationConstants.CompoundConstant
import uk.gov.justice.digital.hmpps.locationsinsideprison.resource.LocationConstants.Constant

@Entity
class ServiceUsage(
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  val id: Long? = null,

  @ManyToOne(fetch = FetchType.LAZY)
  val location: Location,

  @Enumerated(EnumType.STRING)
  val serviceType: ServiceType,

) : Comparable<ServiceUsage> {

  companion object {
    private val COMPARATOR = compareBy<ServiceUsage>
      { it.location }
      .thenBy { it.serviceType.sequence }
  }

  override fun compareTo(other: ServiceUsage) = COMPARATOR.compare(this, other)

  fun toDto() = ServiceUsingLocationDto(
    serviceType = serviceType,
    serviceFamilyType = serviceType.serviceFamily,
  )

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other == null || Hibernate.getClass(this) != Hibernate.getClass(other)) return false

    other as ServiceUsage

    if (location != other.location) return false
    if (serviceType.sequence != other.serviceType.sequence) return false
    if (serviceType != other.serviceType) return false

    return true
  }

  override fun hashCode(): Int {
    var result = location.hashCode()
    result = 31 * result + serviceType.sequence.hashCode()
    result = 31 * result + serviceType.hashCode()

    return result
  }
}

enum class ServiceFamilyType(
  val description: String,
  val sequence: Int = 99,
  val editableInParent: Boolean = false,
) {
  ACTIVITIES_APPOINTMENTS("Activities and appointments", 1, editableInParent = true),
  VIDEO_LINK_APPOINTMENTS("Book a video link", 2, editableInParent = true),
  ADJUDICATIONS("Adjudications", 3),
  INTERNAL_MOVEMENTS("Internal movements", 4),
  OFFICIAL_VISITS("Official visits", 5),
  USE_OF_FORCE("Use of force", 6),
  ;

  fun toDto() = CompoundConstant(
    key = name,
    description = description,
    values = ServiceType.entries.sortedBy { it.sequence }
      .filter { it.serviceFamily == this && !it.withdrawn }
      .map { Constant(key = it.name, description = it.description, additionalInformation = it.additionalInformation) },
  )

  fun getServiceTypes() = ServiceType.entries.filter { it.serviceFamily == this }
}

enum class ServiceType(
  val description: String,
  val nonResidentialUsageType: NonResidentialUsageType? = null,
  val serviceFamily: ServiceFamilyType,
  val additionalInformation: String,
  val sequence: Int = 99,
  val nonResidentialLocationType: NonResidentialLocationType? = null,
  /**
   * Which [nonResidentialLocationType] wins when a location is used by more than one service that maps
   * to a location type. Lowest wins. Adjudications takes precedence because NOMIS looks up adjudication
   * hearing rooms by the ADJU location type and fails outright without one.
   */
  val locationTypePrecedence: Int = 99,
  /**
   * A withdrawn service is left out of the service type constants, so services stop offering it, but is still
   * accepted and returned so that clients holding an older copy of the constants keep working. It is then removed.
   */
  val withdrawn: Boolean = false,
) {
  APPOINTMENT(description = "Appointments", NonResidentialUsageType.APPOINTMENT, ServiceFamilyType.ACTIVITIES_APPOINTMENTS, additionalInformation = "For example, a counselling session.", sequence = 1),
  PROGRAMMES_AND_ACTIVITIES(description = "Programmes and activities", NonResidentialUsageType.PROGRAMMES_ACTIVITIES, ServiceFamilyType.ACTIVITIES_APPOINTMENTS, additionalInformation = "For example, a workshop or lesson.", sequence = 2),
  VIDEO_LINK(description = "Book a video link", nonResidentialUsageType = null, ServiceFamilyType.VIDEO_LINK_APPOINTMENTS, additionalInformation = "For example, managing a court hearing or probation meeting via video link.", sequence = 3, nonResidentialLocationType = NonResidentialLocationType.VIDEO_LINK, locationTypePrecedence = 2),
  HEARING_LOCATION(description = "Adjudications - hearing location", NonResidentialUsageType.ADJUDICATION_HEARING, ServiceFamilyType.ADJUDICATIONS, additionalInformation = "For adjudication hearings.", sequence = 4, nonResidentialLocationType = NonResidentialLocationType.ADJUDICATION_ROOM, locationTypePrecedence = 1),
  LOCATION_OF_INCIDENT(description = "Adjudications - location of incident", NonResidentialUsageType.OCCURRENCE, ServiceFamilyType.ADJUDICATIONS, additionalInformation = "For example, a location where an occurrence led to an adjudication hearing.", sequence = 5),
  INTERNAL_MOVEMENTS(description = "Internal movements", NonResidentialUsageType.MOVEMENT, ServiceFamilyType.INTERNAL_MOVEMENTS, additionalInformation = "To record the location of unlocked prisoners within this establishment.", sequence = 6),
  OFFICIAL_VISITS(description = "Official visits", NonResidentialUsageType.VISIT, ServiceFamilyType.OFFICIAL_VISITS, additionalInformation = "For example, arranging a face to face visit with a solicitor.", sequence = 7),
  USE_OF_FORCE(description = "Use of force", NonResidentialUsageType.OCCURRENCE, ServiceFamilyType.USE_OF_FORCE, additionalInformation = "To report where a use of force incident took place.", sequence = 8),

  // MAPB-1208: never used by any service. Withdrawn first, then removed once clients' cached constants have expired.
  VIDEO_ENABLED(description = "Video enabled", nonResidentialUsageType = null, ServiceFamilyType.VIDEO_LINK_APPOINTMENTS, additionalInformation = "For rooms that can host any type of video meeting.", sequence = 9, withdrawn = true),
  ;

  /**
   * Cross-cutting services are DPS-only labels that are not derived from a NOMIS usage type or
   * location type, so they must be preserved when a location is re-synced from NOMIS.
   */
  val crossCutting: Boolean
    get() = nonResidentialUsageType == null && nonResidentialLocationType == null
}
