package uk.gov.justice.digital.hmpps.locationsinsideprison.config

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.any
import com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.anyUrl
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.github.tomakehurst.wiremock.http.Fault
import com.github.tomakehurst.wiremock.stubbing.Scenario
import io.netty.channel.unix.Errors
import io.netty.handler.timeout.ReadTimeoutException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.kotlin.mock
import org.springframework.http.client.reactive.ReactorClientHttpConnector
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientRequestException
import org.springframework.web.reactive.function.client.WebClientResponseException
import org.springframework.web.reactive.function.client.bodyToMono
import reactor.core.publisher.Mono
import reactor.netty.http.client.HttpClient
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

class DroppedConnectionRetryTest {
  private val server = WireMockServer(wireMockConfig().dynamicPort())
  private lateinit var webClient: WebClient

  @BeforeEach
  fun setUp() {
    server.start()
    webClient = webClient(server.port())
  }

  @AfterEach
  fun tearDown() = server.stop()

  @ParameterizedTest
  @EnumSource(Fault::class, names = ["EMPTY_RESPONSE", "CONNECTION_RESET_BY_PEER"])
  fun `tries a read once more when the connection is dropped`(fault: Fault) {
    dropConnections(fault, times = 1)

    assertThat(read()).isEqualTo("the answer")
    server.verify(2, anyRequestedFor(urlEqualTo("/read")))
  }

  @Test
  fun `sends the search terms again when a search is retried`() {
    dropConnections(Fault.EMPTY_RESPONSE, times = 1)

    assertThat(post("/attribute-search?size=1")).isEqualTo("the answer")
    server.verify(2, postRequestedFor(urlEqualTo("/attribute-search?size=1")).withRequestBody(equalTo("the body")))
  }

  @Test
  fun `gives up after one more try, with the original error`() {
    dropConnections(Fault.EMPTY_RESPONSE, times = 2)

    assertThatThrownBy { read() }.isInstanceOf(WebClientRequestException::class.java)
    server.verify(2, anyRequestedFor(anyUrl()))
  }

  @Test
  fun `never retries a write`() {
    dropConnections(Fault.EMPTY_RESPONSE, times = 1)

    assertThatThrownBy { post("/write") }.isInstanceOf(WebClientRequestException::class.java)
    server.verify(1, anyRequestedFor(anyUrl()))
  }

  @Test
  fun `does not retry when the other service is too slow`() {
    server.stubFor(any(anyUrl()).willReturn(aResponse().withFixedDelay(1000)))

    assertThatThrownBy { read() }.hasCauseInstanceOf(ReadTimeoutException::class.java)
    server.verify(1, anyRequestedFor(anyUrl()))
  }

  @Test
  fun `does not retry when the other service answers with an error`() {
    server.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(503)))

    assertThatThrownBy { read() }.isInstanceOf(WebClientResponseException.ServiceUnavailable::class.java)
    server.verify(1, anyRequestedFor(anyUrl()))
  }

  @Test
  fun `does not retry when the other service refuses the connection`() {
    server.stop()

    assertThatThrownBy { read() }.hasCauseInstanceOf(ConnectException::class.java)
    assertThat(callsMadeWhenFailingWith(ConnectException("Connection refused"))).isEqualTo(1)
  }

  @Test
  fun `does not retry when there is no route to the other service`() {
    assertThat(callsMadeWhenFailingWith(NoRouteToHostException("No route to host"))).isEqualTo(1)
  }

  @Test
  fun `retries the error that Linux gives for a dropped connection`() {
    // mocked because it can only be created on Linux
    assertThat(callsMadeWhenFailingWith(mock<Errors.NativeIoException>())).isEqualTo(2)
  }

  private fun callsMadeWhenFailingWith(cause: IOException): Int {
    val calls = AtomicInteger()
    val failing = WebClient.builder()
      .filter(retryReadOnDroppedConnection())
      .exchangeFunction { request ->
        Mono.defer {
          calls.incrementAndGet()
          Mono.error(WebClientRequestException(cause, request.method(), request.url(), request.headers()))
        }
      }
      .build()

    assertThatThrownBy { failing.get().uri("http://localhost/read").retrieve().bodyToMono<String>().block() }
      .isInstanceOf(WebClientRequestException::class.java)
      .cause().isSameAs(cause)
    return calls.get()
  }

  private fun webClient(port: Int) = WebClient.builder()
    .baseUrl("http://localhost:$port")
    .clientConnector(ReactorClientHttpConnector(HttpClient.create().responseTimeout(Duration.ofMillis(500))))
    .filter(retryReadOnDroppedConnection())
    .build()

  private fun read() = webClient.get().uri("/read").retrieve().bodyToMono<String>().block()

  private fun post(uri: String) = webClient.post().uri(uri).bodyValue("the body").retrieve().bodyToMono<String>().block()

  private fun dropConnections(fault: Fault, times: Int) {
    val states = listOf(Scenario.STARTED) + (1..times).map { "dropped $it" }
    states.zipWithNext { state, nextState ->
      server.stubFor(
        any(anyUrl()).inScenario("dropped connections").whenScenarioStateIs(state).willSetStateTo(nextState)
          .willReturn(aResponse().withFault(fault)),
      )
    }
    server.stubFor(
      any(anyUrl()).inScenario("dropped connections").whenScenarioStateIs(states.last())
        .willReturn(aResponse().withBody("the answer")),
    )
  }
}
