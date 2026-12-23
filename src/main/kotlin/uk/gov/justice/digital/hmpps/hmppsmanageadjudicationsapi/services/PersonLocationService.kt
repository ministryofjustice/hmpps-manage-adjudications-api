package uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.services

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientResponseException
import org.springframework.web.util.UriBuilder
import java.net.URI
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * A period in custody from the Person Location API. This replaces the NOMIS booking where a rule means
 * "this time in custody" (ADR-NX-04).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class PeriodOfCustody(
  val commencedAt: LocalDateTime,
  /** Empty while the period is current. */
  val concludedAt: LocalDateTime? = null,
  /** For example ACTIVE, TEMPORARY_ABSENCE, COMPLETED, UNLAWFULLY_AT_LARGE or DECEASED. */
  val status: PeriodOfCustodyStatus,
  val previousPeriod: PreviousPeriodOfCustody? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class PeriodOfCustodyStatus(
  val code: String,
  val description: String,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class PreviousPeriodOfCustody(
  val concludedAt: LocalDateTime,
)

@Service
class PersonLocationService(
  @Qualifier("personLocationWebClient") private val webClient: WebClient,
) {

  /**
   * The prisoner's most recent period in custody, which may have ended, or null if they have none.
   */
  fun getLatestPeriodOfCustody(prisonerNumber: String): PeriodOfCustody? = getOrNull {
    it.path("/integrations/people/{prisonerNumber}/periods-of-custody/latest").build(prisonerNumber)
  }

  /**
   * The prisoner's period in custody at the given time, or null if they were not in custody then.
   */
  fun getPeriodOfCustodyAt(prisonerNumber: String, at: LocalDateTime): PeriodOfCustody? = getOrNull {
    it.path("/integrations/people/{prisonerNumber}/periods-of-custody/at")
      .queryParam("anchorDateTime", at.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
      .build(prisonerNumber)
  }

  private fun getOrNull(uri: (UriBuilder) -> URI): PeriodOfCustody? = try {
    webClient.get()
      .uri(uri)
      .retrieve()
      .bodyToMono(PeriodOfCustody::class.java)
      .block()
  } catch (e: WebClientResponseException) {
    if (e.statusCode == HttpStatus.NOT_FOUND) null else throw e
  }
}
