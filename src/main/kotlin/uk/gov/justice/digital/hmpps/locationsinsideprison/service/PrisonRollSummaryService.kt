package uk.gov.justice.digital.hmpps.locationsinsideprison.service

import com.github.benmanes.caffeine.cache.AsyncCache
import io.swagger.v3.oas.annotations.media.Schema
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Mono
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.TimeoutException

/**
 * The headline roll figures for a prison (MAPB-1239), shown on the DPS home page and so asked for on every visit to it.
 *
 * The figures follow the same rules as [PrisonRollCountService.getPrisonRollCount], but are worked out without fetching
 * every prisoner or loading any locations, and are kept for a few minutes for each prison.
 *
 * Deliberately not transactional: nothing here uses the database, so no connection is held while waiting for other
 * services.
 */
@Service
class PrisonRollSummaryService(
  private val prisonerSearchService: PrisonerSearchService,
  private val prisonApiService: PrisonApiService,
  private val prisonRollSummaryCache: AsyncCache<PrisonRollSummaryKey, PrisonRollSummary>,
  private val clock: Clock,
  @param:Value($$"${roll-count.summary.timeout}") private val timeout: Duration,
) {
  companion object {
    val log: Logger = LoggerFactory.getLogger(this::class.java)
  }

  /**
   * Requests for the same prison that arrive while its figures are being fetched share that one fetch. A failed fetch is
   * not kept, so the next request tries again.
   */
  fun getPrisonRollSummary(prisonId: String): PrisonRollSummary {
    val summary = prisonRollSummaryCache.get(PrisonRollSummaryKey(prisonId, LocalDate.now(clock))) { key, _ ->
      fetchSummary(key).toFuture().thenApply { checkNotNull(it) { "No roll count figures returned for $prisonId" } }
    }
    // one caller giving up must not cancel the fetch for the others
    return Mono.fromFuture(summary, true).block()!!
  }

  private fun fetchSummary(key: PrisonRollSummaryKey): Mono<PrisonRollSummary> = Mono.zip(
    prisonerSearchService.countPrisonersCurrentlyIn(key.prisonId),
    prisonApiService.findMovementTodayInAndOutOfPrison(key.prisonId).map { it.inOutMovementsToday },
  )
    .flatMap { figures ->
      val (currentRoll, movementsToday) = figures.t1 to figures.t2
      consecutiveOutMoves(key, movementsToday).map { consecutiveOutMoves ->
        PrisonRollSummary(
          prisonId = key.prisonId,
          numUnlockRollToday = unlockRoll(currentRoll, movementsToday, consecutiveOutMoves),
          numCurrentPopulation = currentRoll,
          numArrivedToday = movementsToday.`in`,
          numOutToday = movementsToday.out,
        )
      }
    }
    .timeout(timeout)
    .onErrorMap(TimeoutException::class.java) {
      log.warn("Roll count summary for {} was not available within {}", key.prisonId, timeout)
      ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Roll count summary for ${key.prisonId} is not available")
    }

  private fun consecutiveOutMoves(key: PrisonRollSummaryKey, movementsToday: MovementCount): Mono<Int> = if (movementsToday.out > 1) {
    prisonApiService.findOffenderMovementOutOfPrison(key.prisonId, key.date)
      .defaultIfEmpty(emptyList())
      .map(::getConsecutiveOutMoveCount)
  } else {
    Mono.just(0)
  }
}

/** The date is part of the key so that yesterday's arrivals and departures are never shown after midnight. */
data class PrisonRollSummaryKey(
  val prisonId: String,
  val date: LocalDate,
)

@Schema(description = "Headline roll count figures for a prison")
data class PrisonRollSummary(
  @param:Schema(description = "Prison Id", example = "MDI", required = true)
  val prisonId: String,
  @param:Schema(description = "Unlock roll today", example = "1002", required = true)
  val numUnlockRollToday: Int,
  @param:Schema(description = "Current population", example = "1000", required = true)
  val numCurrentPopulation: Int,
  @param:Schema(description = "Arrived today", example = "3", required = true)
  val numArrivedToday: Int,
  @param:Schema(description = "Out today", example = "5", required = true)
  val numOutToday: Int,
)
