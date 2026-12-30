package uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.services

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientResponseException
import java.time.LocalDateTime

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PersonLocationServiceTest {

  private val server = WireMockServer(wireMockConfig().dynamicPort())
  private lateinit var service: PersonLocationService

  @BeforeAll
  fun start() {
    server.start()
    service = PersonLocationService(WebClient.builder().baseUrl(server.baseUrl()).build())
  }

  @AfterAll
  fun stop() = server.stop()

  @BeforeEach
  fun reset() = server.resetAll()

  private fun respond(path: String, status: Int, body: String = "") = server.stubFor(
    get(urlEqualTo(path)).willReturn(
      aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body),
    ),
  )

  @Test
  fun `returns the latest period in custody`() {
    respond(
      "/integrations/people/A1234AA/periods-of-custody/latest",
      200,
      """
        {
          "commencedAt": "2026-03-01T10:15:30",
          "status": { "code": "ACTIVE", "description": "Active" },
          "previousPeriod": { "concludedAt": "2025-11-20T09:00:00.123456" }
        }
      """,
    )

    assertThat(service.getLatestPeriodOfCustody("A1234AA")).isEqualTo(
      PeriodOfCustody(
        commencedAt = LocalDateTime.of(2026, 3, 1, 10, 15, 30),
        concludedAt = null,
        status = PeriodOfCustodyStatus("ACTIVE", "Active"),
        previousPeriod = PreviousPeriodOfCustody(LocalDateTime.of(2025, 11, 20, 9, 0, 0, 123456000)),
      ),
    )
  }

  @Test
  fun `returns a period that has ended`() {
    respond(
      "/integrations/people/A1234AA/periods-of-custody/latest",
      200,
      """
        {
          "commencedAt": "2024-01-05T08:00:00",
          "concludedAt": "2025-06-30T14:00:00",
          "status": { "code": "COMPLETED", "description": "Completed" }
        }
      """,
    )

    val period = service.getLatestPeriodOfCustody("A1234AA")!!
    assertThat(period.concludedAt).isEqualTo(LocalDateTime.of(2025, 6, 30, 14, 0))
    assertThat(period.previousPeriod).isNull()
  }

  @Test
  fun `returns null when the prisoner has never been in custody`() {
    respond("/integrations/people/A1234AA/periods-of-custody/latest", 404, """{ "status": 404 }""")

    assertThat(service.getLatestPeriodOfCustody("A1234AA")).isNull()
  }

  @Test
  fun `asks for the period at a given time, with seconds`() {
    respond(
      "/integrations/people/A1234AA/periods-of-custody/at?anchorDateTime=2026-12-01T10:00:00",
      200,
      """{ "commencedAt": "2026-03-01T10:15:30", "status": { "code": "TEMPORARY_ABSENCE", "description": "Temporary absence" } }""",
    )

    val period = service.getPeriodOfCustodyAt("A1234AA", LocalDateTime.of(2026, 12, 1, 10, 0))!!
    assertThat(period.status.code).isEqualTo("TEMPORARY_ABSENCE")
  }

  @Test
  fun `returns null when the prisoner was not in custody at that time`() {
    respond("/integrations/people/A1234AA/periods-of-custody/at?anchorDateTime=2020-01-01T00:00:00", 404)

    assertThat(service.getPeriodOfCustodyAt("A1234AA", LocalDateTime.of(2020, 1, 1, 0, 0))).isNull()
  }

  @Test
  fun `passes on other errors`() {
    respond("/integrations/people/A1234AA/periods-of-custody/latest", 500)

    assertThrows<WebClientResponseException.InternalServerError> { service.getLatestPeriodOfCustody("A1234AA") }
  }
}
