package uk.gov.justice.digital.hmpps.locationsinsideprison.config

import com.github.benmanes.caffeine.cache.AsyncCache
import com.github.benmanes.caffeine.cache.Caffeine
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.cache.CacheManager
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.EnableCaching
import org.springframework.cache.concurrent.ConcurrentMapCacheManager
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.PrisonRollSummary
import uk.gov.justice.digital.hmpps.locationsinsideprison.service.PrisonRollSummaryKey
import java.time.Duration
import java.util.concurrent.TimeUnit

@Configuration
@EnableCaching
@EnableScheduling
class CacheConfiguration {

  @Bean
  fun cacheManager(): CacheManager = ConcurrentMapCacheManager(PRISON_NAMES_CACHE_NAME)

  @CacheEvict(value = [PRISON_NAMES_CACHE_NAME], allEntries = true)
  @Scheduled(fixedDelay = TTL_PRISON_NAMES, timeUnit = TimeUnit.HOURS)
  fun cacheEvictPrisonNames() {
    log.info("Evicting cache: $PRISON_NAMES_CACHE_NAME after $TTL_PRISON_NAMES hours")
  }

  /** Held separately in each pod, so two pods can briefly give different figures for the same prison. */
  @Bean
  fun prisonRollSummaryCache(
    @Value($$"${roll-count.summary.cache-ttl}") timeToLive: Duration,
  ): AsyncCache<PrisonRollSummaryKey, PrisonRollSummary> = Caffeine.newBuilder()
    .expireAfterWrite(timeToLive)
    .maximumSize(MAX_PRISON_ROLL_SUMMARIES)
    .buildAsync()

  companion object {
    val log: org.slf4j.Logger = LoggerFactory.getLogger(this::class.java)
    const val PRISON_NAMES_CACHE_NAME: String = "prisonNames"
    const val TTL_PRISON_NAMES: Long = 24
    const val MAX_PRISON_ROLL_SUMMARIES: Long = 1000
  }
}
