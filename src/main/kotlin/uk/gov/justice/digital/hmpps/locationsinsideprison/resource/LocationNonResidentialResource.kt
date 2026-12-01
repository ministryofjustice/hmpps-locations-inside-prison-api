package uk.gov.justice.digital.hmpps.locationsinsideprison.resource

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springdoc.core.annotations.ParameterObject
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.data.web.PageableDefault
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CreateNonResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CreateOrUpdateNonResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.CreatePropertyLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.Location
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.LocationStatus
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PatchNonResidentialLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.PropertyLocationDto
import uk.gov.justice.digital.hmpps.locationsinsideprison.dto.UpdatePropertyLocationRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.NonResidentialLocationType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ServiceFamilyType
import uk.gov.justice.digital.hmpps.locationsinsideprison.jpa.ServiceType
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.AlignChildrenToParentNameReport
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.AlignChildrenToParentNameRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.InternalLocationDomainEventType
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.NonResidentialCountService
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.NonResidentialCounts
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.NonResidentialLocationDTO
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.NonResidentialService
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.NonResidentialSummary
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.TidyLocalNamesReport
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.TidyLocalNamesRequest
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.buildEventsToPublishOnUpdate
import java.util.*

@RestController
@Validated
@RequestMapping("/locations", produces = [MediaType.APPLICATION_JSON_VALUE])
@Tag(
  name = "Non-residential functions",
  description = "Information in non-residential locations and CRUD operations on them",
)
class LocationNonResidentialResource(
  private val nonResidentialService: NonResidentialService,
  private val nonResidentialCountService: NonResidentialCountService,
) : EventBase() {

  @GetMapping("/non-residential/{id}")
  @ResponseStatus(HttpStatus.OK)
  @PreAuthorize("hasRole('ROLE_VIEW_LOCATIONS')")
  @Operation(
    summary = "Returns non-residential information for this ID",
    description = "Requires role VIEW_LOCATIONS",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns location",
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the VIEW_LOCATIONS role",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Data not found",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun getNonResidentialLocation(
    @Schema(description = "The non-residential location Id", example = "de91dfa7-821f-4552-a427-bf2f32eafeb0", required = true)
    @PathVariable
    id: UUID,
  ) = nonResidentialService.getById(id = id)
    ?: throw LocationNotFoundException(id.toString())

  @PostMapping("/non-residential/batch", produces = [MediaType.APPLICATION_JSON_VALUE])
  @ResponseStatus(HttpStatus.OK)
  @PreAuthorize("hasRole('ROLE_VIEW_LOCATIONS')")
  @Operation(
    summary = "Returns non-residential location information for the supplied ids in one call",
    description = "Resolves several locations at once. Only ids that are non-residential locations are " +
      "returned; residential or unknown ids are silently omitted. Requires role VIEW_LOCATIONS",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns the matching non-residential locations",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the VIEW_LOCATIONS role",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun getNonResidentialLocationsByIds(
    @RequestBody
    @Validated
    ids: List<UUID>,
  ): List<NonResidentialLocationDTO> = nonResidentialService.getByIds(ids)

  @PostMapping("/non-residential", produces = [MediaType.APPLICATION_JSON_VALUE])
  @PreAuthorize("hasRole('ROLE_MAINTAIN_LOCATIONS') and hasAuthority('SCOPE_write')")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
    summary = "Creates a non-residential location, not used by UI, data fixes only",
    description = "Requires role MAINTAIN_LOCATIONS and write scope",
    responses = [
      ApiResponse(
        responseCode = "201",
        description = "Returns created location",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the MAINTAIN_LOCATIONS role with write scope.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Data not found",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "409",
        description = "Location already exists",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun createNonResidentialLocation(
    @RequestBody
    @Validated
    createNonResidentialLocationRequest: CreateNonResidentialLocationRequest,
  ): Location = eventPublishAndAudit(
    InternalLocationDomainEventType.LOCATION_CREATED,
  ) {
    nonResidentialService.createNonResidentialLocation(createNonResidentialLocationRequest)
  }

  @PostMapping("/non-residential/{prisonId}", produces = [MediaType.APPLICATION_JSON_VALUE])
  @PreAuthorize("hasRole('ROLE_MAINTAIN_LOCATIONS') and hasAuthority('SCOPE_write')")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
    summary = "Creates a non-residential location in a specified prison with basic data",
    description = "Requires role MAINTAIN_LOCATIONS and write scope",
    responses = [
      ApiResponse(
        responseCode = "201",
        description = "Returns created location",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the MAINTAIN_LOCATIONS role with write scope.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Data not found",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "409",
        description = "Location already exists",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun createBasicNonResidentialLocation(
    @Schema(description = "Prison Id", example = "MDI", required = true, minLength = 3, maxLength = 5, pattern = "^[A-Z]{2}I|ZZGHI$")
    @Size(min = 3, message = "Prison ID must be a minimum of 3 characters")
    @NotBlank(message = "Prison ID cannot be blank")
    @Size(max = 5, message = "Prison ID cannot be more than 5 characters")
    @Pattern(regexp = "^[A-Z]{2}I|ZZGHI$", message = "Prison ID must be 3 characters ending in an I or ZZGHI")
    @PathVariable
    prisonId: String,
    @RequestBody
    @Validated
    createRequest: CreateOrUpdateNonResidentialLocationRequest,
  ): NonResidentialLocationDTO = eventPublishNonResiAndAudit(
    InternalLocationDomainEventType.LOCATION_CREATED,
  ) {
    nonResidentialService.createBasicNonResidentialLocation(prisonId = prisonId, createRequest)
  }

  @PostMapping("/non-residential/prison/{prisonId}/align-children-to-parent-name", produces = [MediaType.APPLICATION_JSON_VALUE])
  @PreAuthorize("hasRole('ROLE_MAINTAIN_LOCATIONS') and hasAuthority('SCOPE_write')")
  @Operation(
    summary = "Gives each parent non-residential location one child with the same name",
    description = "Runs in two steps. Step 1 (ALIGN): for each parent used by a service that has live child " +
      "locations, creates a child with the parent's name and services where none can be kept, or adds the parent's " +
      "missing services to the child kept with that name. An active parent only keeps an active child. " +
      "Step 2 (ARCHIVE_DUPLICATES): archives the other children " +
      "with the parent's name, except those used by a service the kept child is not used by (other than Appointments " +
      "and Activities) or with child locations of their own, which are reported. " +
      "Runs as a dry run unless dryRun is false. " +
      "Requires role MAINTAIN_LOCATIONS and write scope",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns a report of what was done, or would be done on a dry run, for each parent",
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the MAINTAIN_LOCATIONS role with write scope.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun alignChildrenToParentName(
    @Schema(description = "Prison Id", example = "MDI", required = true, minLength = 3, maxLength = 5, pattern = "^[A-Z]{2}I|ZZGHI$")
    @Size(min = 3, message = "Prison ID must be a minimum of 3 characters")
    @NotBlank(message = "Prison ID cannot be blank")
    @Size(max = 5, message = "Prison ID cannot be more than 5 characters")
    @Pattern(regexp = "^[A-Z]{2}I|ZZGHI$", message = "Prison ID must be 3 characters ending in an I or ZZGHI")
    @PathVariable
    prisonId: String,
    @RequestBody
    request: AlignChildrenToParentNameRequest,
  ): AlignChildrenToParentNameReport {
    val result = nonResidentialService.alignChildrenToParentName(prisonId, request)
    eventPublish {
      mapOf(
        InternalLocationDomainEventType.LOCATION_AMENDED to result.amended,
        InternalLocationDomainEventType.LOCATION_CREATED to result.created,
      )
    }
    return result.report
  }

  @PostMapping("/non-residential/prison/{prisonId}/tidy-local-names", produces = [MediaType.APPLICATION_JSON_VALUE])
  @PreAuthorize("hasRole('ROLE_MAINTAIN_LOCATIONS') and hasAuthority('SCOPE_write')")
  @Operation(
    summary = "Removes spaces from the start and end of non-residential location names in a prison",
    description = "Tidies names such as ' Gym' or 'Gym ' to 'Gym'. A location is skipped when another location in the " +
      "prison already has the tidied name. Runs as a dry run unless dryRun is false. " +
      "Requires role MAINTAIN_LOCATIONS and write scope",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns a report of what was done, or would be done on a dry run, for each location",
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the MAINTAIN_LOCATIONS role with write scope.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun tidyLocalNames(
    @Schema(description = "Prison Id", example = "MDI", required = true, minLength = 3, maxLength = 5, pattern = "^[A-Z]{2}I|ZZGHI$")
    @Size(min = 3, message = "Prison ID must be a minimum of 3 characters")
    @NotBlank(message = "Prison ID cannot be blank")
    @Size(max = 5, message = "Prison ID cannot be more than 5 characters")
    @Pattern(regexp = "^[A-Z]{2}I|ZZGHI$", message = "Prison ID must be 3 characters ending in an I or ZZGHI")
    @PathVariable
    prisonId: String,
    @RequestBody
    request: TidyLocalNamesRequest,
  ): TidyLocalNamesReport {
    val result = nonResidentialService.tidyLocalNames(prisonId, request)
    eventPublish {
      mapOf(InternalLocationDomainEventType.LOCATION_AMENDED to result.amended)
    }
    return result.report
  }

  @PutMapping("/non-residential/{id}")
  @PreAuthorize("hasRole('ROLE_MAINTAIN_LOCATIONS') and hasAuthority('SCOPE_write')")
  @Operation(
    summary = "Update of a non-residential location",
    description = "Requires role MAINTAIN_LOCATIONS and write scope",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns updated location",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the MAINTAIN_LOCATIONS role with write scope.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Data not found",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "409",
        description = "Location already exists",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun updateNonResidentialLocation(
    @Schema(description = "The location Id", example = "de91dfa7-821f-4552-a427-bf2f32eafeb0", required = true)
    @PathVariable
    id: UUID,
    @RequestBody @Validated updateRequest: CreateOrUpdateNonResidentialLocationRequest,
  ): NonResidentialLocationDTO {
    val (location, auditType) = nonResidentialService.updateNonResidentialLocation(id, updateRequest)
    eventPublishNonResiAndAudit(InternalLocationDomainEventType.LOCATION_AMENDED, auditType) { location }
    return location
  }

  @PatchMapping("/non-residential/{id}")
  @PreAuthorize("hasRole('ROLE_MAINTAIN_LOCATIONS') and hasAuthority('SCOPE_write')")
  @Operation(
    summary = "Partial update of a non-residential location, not used by UI, data fixes only",
    description = "Requires role MAINTAIN_LOCATIONS and write scope",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns updated location",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the MAINTAIN_LOCATIONS role with write scope.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Data not found",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "409",
        description = "Location already exists",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun patchNonResidentialLocation(
    @Schema(description = "The location Id", example = "de91dfa7-821f-4552-a427-bf2f32eafeb0", required = true)
    @PathVariable
    id: UUID,
    @RequestBody
    @Validated
    patchLocationRequest: PatchNonResidentialLocationRequest,
  ): Location {
    val results = nonResidentialService.updateNonResidentialLocation(id, patchLocationRequest)
    eventPublish(buildEventsToPublishOnUpdate(results))
    audit(id.toString()) { results.location.copy(childLocations = null, parentLocation = null) }
    return results.location
  }

  @PatchMapping("/non-residential/key/{key}")
  @PreAuthorize("hasRole('ROLE_MAINTAIN_LOCATIONS') and hasAuthority('SCOPE_write')")
  @Operation(
    summary = "Partial update of a non-residential location, not used by UI, data fixes only",
    description = "Requires role MAINTAIN_LOCATIONS and write scope",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns updated location",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the MAINTAIN_LOCATIONS role with write scope.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Data not found",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "409",
        description = "Location already exists",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun patchNonResidentialLocationByKey(
    @Schema(description = "The location key", example = "MDI-VISIT", required = true)
    @PathVariable
    key: String,
    @RequestBody
    @Validated
    patchLocationRequest: PatchNonResidentialLocationRequest,
  ): Location {
    val results = nonResidentialService.updateNonResidentialLocation(key, patchLocationRequest)
    eventPublish(buildEventsToPublishOnUpdate(results))
    audit(key) { results.location.copy(childLocations = null, parentLocation = null) }
    return results.location
  }

  @PutMapping("/non-residential/{id}/hide")
  @PreAuthorize("hasRole('ROLE_MAINTAIN_LOCATIONS') and hasAuthority('SCOPE_write')")
  @Operation(
    summary = "Removes a parent non-residential location from the non-residential locations list",
    description = "Hides the location from the list shown to users maintaining non-residential locations. " +
      "This is not a deactivation: the location keeps its status, its child locations are unaffected and it " +
      "remains available to anything that looks it up directly. Only permitted for a parent location that no " +
      "service uses - archive a leaf location instead. Requires role MAINTAIN_LOCATIONS and write scope",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns the hidden location",
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the MAINTAIN_LOCATIONS role with write scope.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Data not found",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "409",
        description = "Location is a leaf location, is still used by a service, or is already hidden",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun hideNonResidentialLocationFromList(
    @Schema(description = "The non-residential location Id", example = "de91dfa7-821f-4552-a427-bf2f32eafeb0", required = true)
    @PathVariable
    id: UUID,
  ): NonResidentialLocationDTO = eventPublishNonResiAndAudit(
    // Amended rather than deactivated - nothing about the location's availability has changed
    InternalLocationDomainEventType.LOCATION_AMENDED,
  ) {
    nonResidentialService.hideFromList(id)
  }

  @GetMapping("/non-residential/prison/{prisonId}/local-name/{localName}")
  @PreAuthorize("hasRole('ROLE_VIEW_LOCATIONS')")
  @ResponseStatus(HttpStatus.OK)
  @Operation(
    summary = "Finds any non-residential location matching the local name for a given prison",
    description = "Requires role VIEW_LOCATIONS",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns locations matching local name",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the VIEW_LOCATIONS role.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "No non-residential location not found with that localName",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun findLocationsByLocalName(
    @Schema(description = "Prison ID where the location is situated", required = true, example = "MDI", minLength = 3, maxLength = 5, pattern = "^[A-Z]{2}I|ZZGHI$")
    @Size(min = 3, message = "Prison ID cannot be blank")
    @Size(max = 5, message = "Prison ID must be 3 characters or ZZGHI")
    @Pattern(regexp = "^[A-Z]{2}I|ZZGHI$", message = "Prison ID must be 3 characters or ZZGHI")
    @PathVariable prisonId: String,
    @Schema(description = "Alternative description to display for location", example = "Wing A", required = true)
    @Size(max = 40, message = "Description must be less than 41 characters")
    @PathVariable localName: String,
  ) = nonResidentialService.findByPrisonIdAndLocalName(prisonId = prisonId, localName = localName)

  @GetMapping("/non-residential/prison/{prisonId}/service/{serviceType}")
  @ResponseStatus(HttpStatus.OK)
  @PreAuthorize("hasRole('ROLE_VIEW_LOCATIONS')")
  @Operation(
    summary = "Return non-residential locations by service for this prison",
    description = "Requires role VIEW_LOCATIONS",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns non-residential locations",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the VIEW_LOCATIONS role",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun getByPrisonAndServiceType(
    @Schema(description = "Prison Id", example = "MDI", required = true, minLength = 3, maxLength = 5, pattern = "^[A-Z]{2}I|ZZGHI$")
    @Size(min = 3, message = "Prison ID must be a minimum of 3 characters")
    @NotBlank(message = "Prison ID cannot be blank")
    @Size(max = 5, message = "Prison ID cannot be more than 5 characters")
    @Pattern(regexp = "^[A-Z]{2}I|ZZGHI$", message = "Prison ID must be 3 characters ending in an I or ZZGHI")
    @PathVariable
    prisonId: String,
    @Schema(description = "Service", example = "HEARING_LOCATION", required = true)
    @PathVariable
    serviceType: ServiceType,
    @RequestParam(name = "sortByLocalName", required = false, defaultValue = "false") sortByLocalName: Boolean = false,
    @RequestParam(name = "formatLocalName", required = false, defaultValue = "false") formatLocalName: Boolean = false,
    @RequestParam(name = "filterParents", required = false, defaultValue = "true") filterParents: Boolean = true,
  ): List<Location> = nonResidentialService.getByPrisonAndServiceType(
    prisonId = prisonId,
    serviceType = serviceType,
    sortByLocalName = sortByLocalName,
    formatLocalName = formatLocalName,
    filterParents = filterParents,
  )

  @GetMapping("/prison/{prisonId}/property")
  @ResponseStatus(HttpStatus.OK)
  @PreAuthorize("hasRole('ROLE_VIEW_LOCATIONS')")
  @Operation(
    summary = "Return the leaf property storage locations, with capacity, for this prison",
    description = "Returns every location that has a PROPERTY non-residential usage (any location type), leaf-only " +
      "so aggregate parents are not double-counted, each carrying the capacity of its PROPERTY usage. Requires role VIEW_LOCATIONS",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns property locations",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the VIEW_LOCATIONS role",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun getPropertyLocations(
    @Schema(description = "Prison Id", example = "MDI", required = true, minLength = 3, maxLength = 5, pattern = "^[A-Z]{2}I|ZZGHI$")
    @Size(min = 3, message = "Prison ID must be a minimum of 3 characters")
    @NotBlank(message = "Prison ID cannot be blank")
    @Size(max = 5, message = "Prison ID cannot be more than 5 characters")
    @Pattern(regexp = "^[A-Z]{2}I|ZZGHI$", message = "Prison ID must be 3 characters ending in an I or ZZGHI")
    @PathVariable
    prisonId: String,
  ): List<PropertyLocationDto> = nonResidentialService.getPropertyLocations(prisonId)

  @GetMapping("/property/{id}")
  @ResponseStatus(HttpStatus.OK)
  @PreAuthorize("hasRole('ROLE_VIEW_LOCATIONS')")
  @Operation(
    summary = "Return a single property storage location, with capacity, by id",
    description = "Returns the property location if it can hold property (has a PROPERTY non-residential usage), " +
      "otherwise 404. Lets callers confirm a location can store property without knowing how that is modelled " +
      "here. Requires role VIEW_LOCATIONS",
    responses = [
      ApiResponse(responseCode = "200", description = "Returns the property location"),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the VIEW_LOCATIONS role",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Not found, or the location cannot store property",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun getPropertyLocation(
    @Schema(description = "The location id", example = "de91dfa7-821f-4552-a427-bf2f32eafeb0", required = true)
    @PathVariable
    id: UUID,
  ): PropertyLocationDto = nonResidentialService.getPropertyLocation(id)
    ?: throw LocationNotFoundException(id.toString())

  @PostMapping("/prison/{prisonId}/property", produces = [MediaType.APPLICATION_JSON_VALUE])
  @PreAuthorize("hasRole('ROLE_MANAGE_PROPERTY_LOCATIONS') and hasAuthority('SCOPE_write')")
  @Operation(
    summary = "Create a property storage location for a prison, or reinstate one that was removed",
    description = "Creates a top-level BOX location with an auto-generated code and a PROPERTY usage carrying the " +
      "given capacity. Removing a property location only drops its PROPERTY usage, so where a location of this " +
      "name had its designation removed it is reinstated with the given capacity - keeping its id, code and " +
      "history - and 200 is returned instead of 201. " +
      "Requires role MANAGE_PROPERTY_LOCATIONS and write scope",
    responses = [
      ApiResponse(responseCode = "200", description = "Returns the property location that was reinstated"),
      ApiResponse(responseCode = "201", description = "Returns the created property location"),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the MANAGE_PROPERTY_LOCATIONS role with write scope.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "409",
        description = "A location with this name already exists in the prison",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun createPropertyLocation(
    @Schema(description = "Prison Id", example = "MDI", required = true, minLength = 3, maxLength = 5, pattern = "^[A-Z]{2}I|ZZGHI$")
    @Size(min = 3, message = "Prison ID must be a minimum of 3 characters")
    @NotBlank(message = "Prison ID cannot be blank")
    @Size(max = 5, message = "Prison ID cannot be more than 5 characters")
    @Pattern(regexp = "^[A-Z]{2}I|ZZGHI$", message = "Prison ID must be 3 characters ending in an I or ZZGHI")
    @PathVariable
    prisonId: String,
    @RequestBody @Validated request: CreatePropertyLocationRequest,
  ): ResponseEntity<PropertyLocationDto> {
    val result = nonResidentialService.createPropertyLocation(prisonId, request)
    // A reinstated location already exists downstream, so it is amended rather than created - announcing a
    // creation would have NOMIS try to add a location it already holds.
    val event = if (result.reinstated) {
      InternalLocationDomainEventType.LOCATION_AMENDED
    } else {
      InternalLocationDomainEventType.LOCATION_CREATED
    }
    eventPublishNonResiAndAudit(event) { result.location }
    val status = if (result.reinstated) HttpStatus.OK else HttpStatus.CREATED
    return ResponseEntity.status(status).body(result.propertyLocation)
  }

  @PutMapping("/property/{id}", produces = [MediaType.APPLICATION_JSON_VALUE])
  @PreAuthorize("hasRole('ROLE_MANAGE_PROPERTY_LOCATIONS') and hasAuthority('SCOPE_write')")
  @Operation(
    summary = "Update a property storage location's name and/or capacity",
    description = "Capacity stays on the PROPERTY usage so it continues to sync to NOMIS. " +
      "Requires role MANAGE_PROPERTY_LOCATIONS and write scope",
    responses = [
      ApiResponse(responseCode = "200", description = "Returns the updated property location"),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the MANAGE_PROPERTY_LOCATIONS role with write scope.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Location not found",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "409",
        description = "A location with this name already exists in the prison",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun updatePropertyLocation(
    @Schema(description = "The location Id", example = "de91dfa7-821f-4552-a427-bf2f32eafeb0", required = true)
    @PathVariable
    id: UUID,
    @RequestBody @Validated request: UpdatePropertyLocationRequest,
  ): PropertyLocationDto {
    val (propertyLocation, location) = nonResidentialService.updatePropertyLocation(id, request)
    eventPublishNonResiAndAudit(InternalLocationDomainEventType.LOCATION_AMENDED) { location }
    return propertyLocation
  }

  @DeleteMapping("/property/{id}", produces = [MediaType.APPLICATION_JSON_VALUE])
  @PreAuthorize("hasRole('ROLE_MANAGE_PROPERTY_LOCATIONS') and hasAuthority('SCOPE_write')")
  @Operation(
    summary = "Remove the property designation from a location",
    description = "Drops the location's PROPERTY usage so it can no longer store property (the location itself is " +
      "not deleted). Reflected to NOMIS as a removed usage. Requires role MANAGE_PROPERTY_LOCATIONS and write scope",
    responses = [
      ApiResponse(responseCode = "200", description = "Returns the location the designation was removed from"),
      ApiResponse(
        responseCode = "400",
        description = "The location is not a property storage location",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the MANAGE_PROPERTY_LOCATIONS role with write scope.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Location not found",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun removePropertyLocation(
    @Schema(description = "The location Id", example = "de91dfa7-821f-4552-a427-bf2f32eafeb0", required = true)
    @PathVariable
    id: UUID,
  ): PropertyLocationDto {
    val (propertyLocation, location) = nonResidentialService.removePropertyLocation(id)
    eventPublishNonResiAndAudit(InternalLocationDomainEventType.LOCATION_AMENDED) { location }
    return propertyLocation
  }

  @GetMapping("/prison/{prisonId}/non-residential-usage-type")
  @ResponseStatus(HttpStatus.OK)
  @PreAuthorize("hasRole('ROLE_VIEW_LOCATIONS')")
  @Operation(
    summary = "Return non-residential locations by usage for this prison",
    description = "Requires role VIEW_LOCATIONS",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns non-residential locations",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the VIEW_LOCATIONS role",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun getLocationsByPrisonWithUsageTypes(
    @Schema(description = "Prison Id", example = "MDI", required = true, minLength = 3, maxLength = 5, pattern = "^[A-Z]{2}I|ZZGHI$")
    @Size(min = 3, message = "Prison ID must be a minimum of 3 characters")
    @NotBlank(message = "Prison ID cannot be blank")
    @Size(max = 5, message = "Prison ID cannot be more than 5 characters")
    @Pattern(regexp = "^[A-Z]{2}I|ZZGHI$", message = "Prison ID must be 3 characters ending in an I or ZZGHI")
    @PathVariable
    prisonId: String,
    @RequestParam(name = "sortByLocalName", required = false, defaultValue = "false") sortByLocalName: Boolean = false,
    @RequestParam(name = "formatLocalName", required = false, defaultValue = "false") formatLocalName: Boolean = false,
    @RequestParam(name = "filterParents", required = false, defaultValue = "true") filterParents: Boolean = true,
  ): List<Location> = nonResidentialService.getByPrisonWithUsageTypes(prisonId = prisonId, sortByLocalName = sortByLocalName, formatLocalName = formatLocalName, filterParents = filterParents)

  @GetMapping("/prison/{prisonId}/non-residential")
  @PreAuthorize("hasRole('ROLE_VIEW_LOCATIONS')")
  @Deprecated("Use /locations/non-residential/summary/{prisonId} instead")
  @Operation(
    summary = "Get a list of active non-residential locations for a prison (excluding RTU)",
    description = "Requires role VIEW_LOCATIONS",
    deprecated = true,
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns a list of non-residential locations for a prison",
      ),
      ApiResponse(
        responseCode = "400",
        description = "Invalid Request",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the VIEW_LOCATIONS role.",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "404",
        description = "Prison not found",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun getNonResidentialLocationsForPrison(
    @Schema(
      description = "Prison Id",
      example = "MDI",
      required = true,
      minLength = 3,
      maxLength = 5,
      pattern = "^[A-Z]{2}I|ZZGHI$",
    )
    @Size(min = 3, message = "Prison ID must be a minimum of 3 characters")
    @NotBlank(message = "Prison ID cannot be blank")
    @Size(max = 5, message = "Prison ID cannot be more than 5 characters")
    @Pattern(regexp = "^[A-Z]{2}I|ZZGHI$", message = "Prison ID must be 3 characters ending in an I or ZZGHI")
    @PathVariable
    prisonId: String,
    @RequestParam(name = "sortByLocalName", required = false, defaultValue = "true") sortByLocalName: Boolean = true,
    @RequestParam(name = "formatLocalName", required = false, defaultValue = "true") formatLocalName: Boolean = true,
  ): List<Location> = nonResidentialService.getActiveNonResidentialLocationsForPrison(
    prisonId = prisonId,
    sortByLocalName = sortByLocalName,
    formatLocalName = formatLocalName,
  )

  @GetMapping("/non-residential/summary/{prisonId}")
  @PreAuthorize("hasRole('ROLE_VIEW_LOCATIONS')")
  @Operation(
    summary = "Get a paged list of non-residential locations for a prison (excluding RTU and property storage)",
    description = "Requires role VIEW_LOCATIONS",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns a paged list of non-residential locations for a prison",
      ),
      ApiResponse(
        responseCode = "400",
        description = "When input parameters are not valid",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the VIEW_LOCATIONS role",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun getPaginatedNonResidentialList(
    @Schema(description = "Prison Id", example = "MDI", required = true, minLength = 3, maxLength = 5, pattern = "^[A-Z]{2}I|ZZGHI$")
    @Size(min = 3, message = "Prison ID must be a minimum of 3 characters")
    @NotBlank(message = "Prison ID cannot be blank")
    @Size(max = 5, message = "Prison ID cannot be more than 5 characters")
    @Pattern(regexp = "^[A-Z]{2}I|ZZGHI$", message = "Prison ID must be 3 characters ending in an I or ZZGHI")
    @PathVariable
    prisonId: String,
    @Schema(description = "Filter by given statuses", example = "[ACTIVE,INACTIVE]", required = false)
    @Parameter(
      description = "Filter by given statuses",
      example = "[ACTIVE,INACTIVE]",
      array = ArraySchema(
        schema = Schema(implementation = LocationStatus::class),
        arraySchema = Schema(
          requiredMode = Schema.RequiredMode.NOT_REQUIRED,
          nullable = true,
          defaultValue = "null",
        ),
      ),
    )
    @RequestParam(required = false)
    status: List<LocationStatus> = listOf(LocationStatus.ACTIVE, LocationStatus.INACTIVE),
    @Schema(description = "Filter by the local name, wildcarded and case insensitive", example = "Work", required = false)
    @Parameter(
      description = "Filter by the local name",
      example = "Work",
    )
    @RequestParam(required = false)
    localName: String? = null,
    @Schema(description = "Filter out parent locations", example = "false", required = false, defaultValue = "false")
    @Parameter(
      description = "Filter parent locations",
      example = "false",
    )
    @RequestParam(required = false)
    filterParents: Boolean = false,
    @Schema(
      description = "Include property storage: locations that can only store property (sole usage of PROPERTY), " +
        "and boxes and shelves with no usage or service at all, which are property stores that have lost their " +
        "PROPERTY usage. Locations used for property alongside another service are always returned.",
      example = "false",
      required = false,
      defaultValue = "false",
    )
    @Parameter(
      description = "Include property storage",
      example = "false",
    )
    @RequestParam(required = false)
    includeProperty: Boolean = false,
    @Schema(description = "Filter by given types", example = "[ADJUDICATION_ROOM,VIDEO_LINK]", required = false)
    @Parameter(
      description = "Filter by given types",
      example = "[ADJUDICATION_ROOM,VIDEO_LINK]",
      array = ArraySchema(
        schema = Schema(implementation = NonResidentialLocationType::class),
        arraySchema = Schema(
          requiredMode = Schema.RequiredMode.NOT_REQUIRED,
          nullable = true,
          defaultValue = "null",
        ),
      ),
    )
    @RequestParam(required = false)
    locationType: List<NonResidentialLocationType>? = null,
    @Schema(description = "Filter by given service families", example = "[ACTIVITIES_APPOINTMENTS,ADJUDICATIONS]", required = false)
    @Parameter(
      description = "Filter by service family",
      example = "[ACTIVITIES_APPOINTMENTS,ADJUDICATIONS]",
      array = ArraySchema(
        schema = Schema(implementation = ServiceFamilyType::class),
        arraySchema = Schema(
          requiredMode = Schema.RequiredMode.NOT_REQUIRED,
          nullable = true,
          defaultValue = "null",
        ),
      ),
    )
    @RequestParam(required = false)
    serviceFamilyType: List<ServiceFamilyType>? = null,
    @Schema(description = "Filter by given service types", example = "[HEARING_LOCATION,APPOINTMENT]", required = false)
    @Parameter(
      description = "Filter by service type. More granular than serviceFamilyType - filters to individual services. " +
        "If both serviceType and serviceFamilyType are supplied, the two are combined (union).",
      example = "[HEARING_LOCATION,APPOINTMENT]",
      array = ArraySchema(
        schema = Schema(implementation = ServiceType::class),
        arraySchema = Schema(
          requiredMode = Schema.RequiredMode.NOT_REQUIRED,
          nullable = true,
          defaultValue = "null",
        ),
      ),
    )
    @RequestParam(required = false)
    serviceType: List<ServiceType>? = null,
    @ParameterObject
    @PageableDefault(page = 0, size = 100, sort = ["localName"], direction = Sort.Direction.ASC)
    pageable: Pageable,
  ): NonResidentialSummary = nonResidentialService.getNonResidentialLocationSummaryForPrison(
    prisonId = prisonId,
    serviceFamilyTypes = serviceFamilyType ?: emptyList(),
    serviceTypes = serviceType ?: emptyList(),
    pageable = pageable,
    statuses = status,
    locationTypes = locationType ?: emptyList(),
    searchByLocalName = localName,
    filterParents = filterParents,
    includeProperty = includeProperty,
  )

  @GetMapping("/non-residential/summary/{prisonId}/counts")
  @PreAuthorize("hasRole('ROLE_VIEW_LOCATIONS')")
  @Operation(
    summary = "Get the number of non-residential locations in a prison's list by status and by service",
    description = "Each number is the total that /locations/non-residential/summary/{prisonId} returns for that one " +
      "status, or for that one service with the ACTIVE, INACTIVE and ARCHIVED statuses together. RTU and property " +
      "storage are left out. Requires role VIEW_LOCATIONS",
    responses = [
      ApiResponse(
        responseCode = "200",
        description = "Returns the number of locations for each status and each service",
      ),
      ApiResponse(
        responseCode = "400",
        description = "When input parameters are not valid",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "401",
        description = "Unauthorized to access this endpoint",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
      ApiResponse(
        responseCode = "403",
        description = "Missing required role. Requires the VIEW_LOCATIONS role",
        content = [Content(mediaType = "application/json", schema = Schema(implementation = ErrorResponse::class))],
      ),
    ],
  )
  fun getNonResidentialCounts(
    @Schema(description = "Prison Id", example = "MDI", required = true, minLength = 3, maxLength = 5, pattern = "^[A-Z]{2}I|ZZGHI$")
    @Size(min = 3, message = "Prison ID must be a minimum of 3 characters")
    @NotBlank(message = "Prison ID cannot be blank")
    @Size(max = 5, message = "Prison ID cannot be more than 5 characters")
    @Pattern(regexp = "^[A-Z]{2}I|ZZGHI$", message = "Prison ID must be 3 characters ending in an I or ZZGHI")
    @PathVariable
    prisonId: String,
    @Schema(description = "Count only leaf locations, as the summary does with filterParents", example = "false", required = false, defaultValue = "false")
    @Parameter(description = "Count only leaf locations", example = "false")
    @RequestParam(required = false)
    filterParents: Boolean = false,
  ): NonResidentialCounts = nonResidentialCountService.getNonResidentialLocationCountsForPrison(
    prisonId = prisonId,
    filterParents = filterParents,
  )
}
