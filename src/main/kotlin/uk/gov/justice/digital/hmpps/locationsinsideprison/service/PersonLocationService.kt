package uk.gov.justice.digital.hmpps.locationsinsideprison.service

import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.bodyToMono
import reactor.core.publisher.Mono

/**
 * Reads today's movements in and out of a prison from the Person Location API.
 *
 * The system client needs ROLE_PERSON_LOCATION__PRISON_ARRIVALS_RO or ROLE_PERSON_LOCATION__PRISON_DEPARTURES_RO.
 */
@Service
class PersonLocationService(
  private val personLocationWebClient: WebClient,
) {

  fun getMovementsToday(prisonId: String): PrisonMovementsToday = findMovementsToday(prisonId).block()!!

  fun findMovementsToday(prisonId: String): Mono<PrisonMovementsToday> = personLocationWebClient
    .get()
    .uri("/integrations/prisons/{prisonId}/arrival-departure-counts", prisonId)
    .retrieve()
    .bodyToMono<ArrivalDepartureCounts>()
    .switchIfEmpty(Mono.error { IllegalStateException("Person Location returned no figures for $prisonId") })
    .map {
      PrisonMovementsToday(
        arrived = it.arrived ?: missing("arrived", prisonId),
        departed = it.departed ?: missing("departed", prisonId),
        enRoute = it.enRoute ?: missing("enRoute", prisonId),
      )
    }

  private fun missing(figure: String, prisonId: String): Nothing = error("Person Location returned no $figure figure for $prisonId")

  /** The figures can be null here so that one missing from the response is an error, and is not read as zero. */
  private data class ArrivalDepartureCounts(
    val arrived: Int?,
    val departed: Int?,
    val enRoute: Int?,
  )
}

/**
 * Movements are counted, not people: someone who goes out and comes back twice has arrived twice and departed twice.
 * Someone who is already out when they are released or transferred is not counted as departing again.
 *
 * Person Location gives zeros, not an error, for a prison it does not know.
 */
data class PrisonMovementsToday(
  val arrived: Int,
  val departed: Int,
  /** People on their way to the prison on a transfer, whichever day they set off. */
  val enRoute: Int,
) {
  fun isEmpty() = arrived == 0 && departed == 0 && enRoute == 0
}
