package uk.gov.justice.digital.hmpps.locationsinsideprison.service

import com.github.benmanes.caffeine.cache.AsyncCache
import com.github.benmanes.caffeine.cache.Caffeine
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.awaitility.kotlin.await
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

class PrisonRollSummaryServiceTest {

  private val prisonerSearchService: PrisonerSearchService = mock()
  private val prisonApiService: PrisonApiService = mock()
  private val clock: Clock = mock()
  private var elapsed = Duration.ZERO
  private val cache: AsyncCache<PrisonRollSummaryKey, PrisonRollSummary> = Caffeine.newBuilder()
    .expireAfterWrite(Duration.ofMinutes(3))
    .ticker { elapsed.toNanos() }
    .buildAsync()
  private val service = PrisonRollSummaryService(prisonerSearchService, prisonApiService, cache, clock, Duration.ofMillis(500))

  @BeforeEach
  fun setUp() {
    whenever(clock.zone).thenReturn(ZoneId.of("Europe/London"))
    timeIs("2026-12-18T23:59:00Z")
    stubFigures("LEI", population = 1000, arrived = 5, out = 1)
  }

  @Test
  fun `works out the unlock roll from the population and today's movements`() {
    assertThat(service.getPrisonRollSummary("LEI")).isEqualTo(
      PrisonRollSummary(prisonId = "LEI", numUnlockRollToday = 996, numCurrentPopulation = 1000, numArrivedToday = 5, numOutToday = 1),
    )
    verify(prisonApiService, never()).findOffenderMovementOutOfPrison(any(), any())
  }

  @Test
  fun `someone who leaves twice in a row is counted once in the unlock roll`() {
    stubFigures("LEI", population = 1000, arrived = 5, out = 3)
    whenever(prisonApiService.findOffenderMovementOutOfPrison("LEI", LocalDate.of(2026, 12, 18))).thenReturn(
      Mono.just(
        listOf(
          OffenderMovement(offenderNo = "A1001AA", movementType = "CRT", movementSequence = "1"),
          OffenderMovement(offenderNo = "A1001AA", movementType = "REL", movementSequence = "2"),
          OffenderMovement(offenderNo = "A1002AA", movementType = "REL", movementSequence = "1"),
        ),
      ),
    )

    val summary = service.getPrisonRollSummary("LEI")

    assertThat(summary.numUnlockRollToday).isEqualTo(997)
    assertThat(summary.numOutToday).isEqualTo(3)
  }

  @Test
  fun `figures are kept for each prison until they expire`() {
    stubFigures("MDI", population = 900, arrived = 0, out = 0)
    service.getPrisonRollSummary("LEI")
    stubFigures("LEI", population = 1001, arrived = 6, out = 1)

    elapsed = Duration.ofSeconds(179)
    assertThat(service.getPrisonRollSummary("LEI").numCurrentPopulation).isEqualTo(1000)
    assertThat(service.getPrisonRollSummary("MDI").numCurrentPopulation).isEqualTo(900)

    elapsed = Duration.ofSeconds(181)
    assertThat(service.getPrisonRollSummary("LEI").numCurrentPopulation).isEqualTo(1001)
  }

  @Test
  fun `yesterday's figures are not shown after midnight`() {
    service.getPrisonRollSummary("LEI")
    stubFigures("LEI", population = 1000, arrived = 0, out = 0)

    timeIs("2026-12-19T00:00:01Z")

    assertThat(service.getPrisonRollSummary("LEI").numArrivedToday).isEqualTo(0)
  }

  @Test
  fun `requests that arrive during a fetch share it`() {
    val population = Sinks.one<Int>()
    whenever(prisonerSearchService.countPrisonersCurrentlyIn("LEI")).thenReturn(population.asMono())
    val results = ConcurrentLinkedQueue<Int>()

    val requests = (1..5).map { thread { results.add(service.getPrisonRollSummary("LEI").numCurrentPopulation) } }
    // the population is only given once every request is waiting for it, so none can be answered from a finished fetch
    await.atMost(Duration.ofSeconds(5)).untilAsserted {
      assertThat(population.currentSubscriberCount()).isEqualTo(1)
      assertThat(requests.map { it.state }).containsOnly(Thread.State.WAITING)
    }
    population.tryEmitValue(1000)
    requests.forEach { it.join(5000) }

    assertThat(results).containsExactly(1000, 1000, 1000, 1000, 1000)
    verify(prisonerSearchService, times(1)).countPrisonersCurrentlyIn("LEI")
  }

  @Test
  fun `a failure is passed on and not kept`() {
    whenever(prisonerSearchService.countPrisonersCurrentlyIn("LEI")).thenReturn(Mono.error(IllegalStateException("Search is down")))
    assertThatThrownBy { service.getPrisonRollSummary("LEI") }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessage("Search is down")

    stubFigures("LEI", population = 1000, arrived = 5, out = 1)
    assertThat(service.getPrisonRollSummary("LEI").numCurrentPopulation).isEqualTo(1000)
  }

  @Test
  fun `gives up when a service is too slow, and tries again next time`() {
    whenever(prisonerSearchService.countPrisonersCurrentlyIn("LEI")).thenReturn(Mono.never())
    assertTimesOut()

    stubFigures("LEI", population = 1000, arrived = 5, out = 1)
    assertThat(service.getPrisonRollSummary("LEI").numCurrentPopulation).isEqualTo(1000)
  }

  @Test
  fun `gives up when the list of people who have left is too slow`() {
    stubFigures("LEI", population = 1000, arrived = 5, out = 3)
    whenever(prisonApiService.findOffenderMovementOutOfPrison("LEI", LocalDate.of(2026, 12, 18))).thenReturn(Mono.never())

    assertTimesOut()
  }

  @Test
  fun `an empty list of people who have left makes no change to the unlock roll`() {
    stubFigures("LEI", population = 1000, arrived = 5, out = 3)
    whenever(prisonApiService.findOffenderMovementOutOfPrison("LEI", LocalDate.of(2026, 12, 18))).thenReturn(Mono.empty())

    assertThat(service.getPrisonRollSummary("LEI").numUnlockRollToday).isEqualTo(998)
  }

  private fun assertTimesOut() {
    assertThatThrownBy { service.getPrisonRollSummary("LEI") }
      .isInstanceOfSatisfying(ResponseStatusException::class.java) {
        assertThat(it.statusCode).isEqualTo(HttpStatus.GATEWAY_TIMEOUT)
      }
  }

  private fun timeIs(time: String) {
    whenever(clock.instant()).thenReturn(Instant.parse(time))
  }

  private fun stubFigures(prisonId: String, population: Int, arrived: Int, out: Int) {
    whenever(prisonerSearchService.countPrisonersCurrentlyIn(prisonId)).thenReturn(Mono.just(population))
    whenever(prisonApiService.findMovementTodayInAndOutOfPrison(prisonId))
      .thenReturn(Mono.just(PrisonRollMovementInfo(inOutMovementsToday = MovementCount(arrived, out), enRouteToday = 0)))
  }
}
