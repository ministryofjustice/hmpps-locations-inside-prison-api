package uk.gov.justice.digital.hmpps.locationsinsideprison.config

import io.netty.channel.unix.Errors
import org.slf4j.LoggerFactory
import org.springframework.http.HttpMethod
import org.springframework.web.reactive.function.client.ClientRequest
import org.springframework.web.reactive.function.client.ExchangeFilterFunction
import org.springframework.web.reactive.function.client.WebClientRequestException
import reactor.netty.http.client.PrematureCloseException
import reactor.util.retry.Retry
import java.net.SocketException

private val log = LoggerFactory.getLogger("uk.gov.justice.digital.hmpps.locationsinsideprison.config.DroppedConnectionRetry")

/**
 * Tries a read once more when its connection is dropped before any answer arrives. Connections are kept open and reused,
 * and the other end can close one just as it is about to be used again (MAPB-1239).
 *
 * Only reads are retried, as a write may have been carried out before the connection was lost. Timeouts are not retried:
 * the caller has already waited, and another call would add to the load on a service that is struggling.
 */
fun retryReadOnDroppedConnection() = ExchangeFilterFunction { request, next ->
  val response = next.exchange(request)
  if (request.isRead()) {
    response.retryWhen(
      Retry.max(1)
        .filter(::isDroppedConnection)
        .doBeforeRetry { log.warn("Retrying a call to {} after its connection was dropped: {}", request.url().host, it.failure().message) }
        // give the caller the original error, as it would have had without a retry
        .onRetryExhaustedThrow { _, signal -> signal.failure() },
    )
  } else {
    response
  }
}

/** Prisoner Search takes its search terms in the body of a POST, but it is still only a read. */
private fun ClientRequest.isRead() = method() == HttpMethod.GET || (method() == HttpMethod.POST && url().path == "/attribute-search")

/**
 * Linux reports a dropped connection as a NativeIoException, other systems as a plain SocketException. The subclasses of
 * SocketException mean that no connection could be made at all, so they are left out.
 */
private fun isDroppedConnection(error: Throwable): Boolean = error is WebClientRequestException &&
  error.cause.let { it is PrematureCloseException || it is Errors.NativeIoException || it?.javaClass == SocketException::class.java }
