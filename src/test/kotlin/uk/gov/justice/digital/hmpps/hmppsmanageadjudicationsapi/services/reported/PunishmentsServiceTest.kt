package uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.services.reported

import jakarta.persistence.EntityNotFoundException
import jakarta.validation.ValidationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.ArgumentCaptor
import org.mockito.kotlin.any
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.controllers.reported.CompleteRehabilitativeActivityRequest
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.controllers.reported.PunishmentRequest
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.controllers.reported.RehabilitativeActivityRequest
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.dtos.LossOfVisitsChangeType
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.dtos.SuspendedPunishmentEvent
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.dtos.toLossOfVisitsEvent
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.HearingOutcome
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.HearingOutcomeCode
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.NotCompletedOutcome
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.OicHearingType
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.Outcome
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.OutcomeCode
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.PrivilegeType
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.Punishment
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.PunishmentSchedule
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.PunishmentType
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.RehabilitativeActivity
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.ReportedAdjudication
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.ReportedAdjudicationStatus
import java.time.LocalDate
import java.time.LocalDateTime

class PunishmentsServiceTest : ReportedAdjudicationTestBase() {

  private val punishmentsService = PunishmentsService(
    reportedAdjudicationRepository,
    offenceCodeLookupService,
    authenticationFacade,
  )

  @Test
  override fun `throws an entity not found if the reported adjudication for the supplied id does not exists`() {
    assertThatThrownBy {
      punishmentsService.create(
        chargeNumber = "1",
        listOf(PunishmentRequest(type = PunishmentType.REMOVAL_ACTIVITY, duration = 1)),
      )
    }.isInstanceOf(EntityNotFoundException::class.java)
      .hasMessageContaining("ReportedAdjudication not found for 1")

    assertThatThrownBy {
      punishmentsService.update(
        chargeNumber = "1",
        listOf(PunishmentRequest(type = PunishmentType.REMOVAL_ACTIVITY, duration = 1)),
      )
    }.isInstanceOf(EntityNotFoundException::class.java)
      .hasMessageContaining("ReportedAdjudication not found for 1")

    whenever(
      reportedAdjudicationRepository.findByStatusAndPrisonerNumberAndPunishmentsSuspendedUntilAfter(
        any(),
        any(),
        any(),
      ),
    ).thenReturn(
      listOf(
        entityBuilder.reportedAdjudication().also {
          it.addPunishment(
            Punishment(
              type = PunishmentType.REMOVAL_WING,
              suspendedUntil = LocalDate.now(),
              schedule =
              mutableListOf(PunishmentSchedule(duration = 10, suspendedUntil = LocalDate.now())),
            ),
          )
        },
      ),
    )
  }

  @Nested
  inner class CreatePunishments {

    private val reportedAdjudication = entityBuilder.reportedAdjudication(dateTime = DATE_TIME_OF_INCIDENT)

    @BeforeEach
    fun `init`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.hearings.first().oicHearingType = OicHearingType.INAD_ADULT
          it.hearings.first().hearingOutcome = HearingOutcome(code = HearingOutcomeCode.COMPLETE, adjudicator = "")
          it.addOutcome(Outcome(code = OutcomeCode.CHARGE_PROVED))
          it.createdByUserId = "test"
          it.createDateTime = LocalDateTime.now()
        },
      )
      whenever(reportedAdjudicationRepository.save(any<ReportedAdjudication>())).thenReturn(reportedAdjudication)
    }

    @Test
    fun `throws a runtime exception if punishments already exist - ie the user has pressed back and resubmitted`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber("1")).thenReturn(
        entityBuilder.reportedAdjudication().also {
          it.addPunishment(
            Punishment(
              type = PunishmentType.CONFINEMENT,
              schedule = mutableListOf(PunishmentSchedule(duration = 0)),
            ),
          )
        },
      )
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(PunishmentRequest(type = PunishmentType.CONFINEMENT, duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("This charge already has punishments - back key detected")
    }

    @CsvSource("ADDITIONAL_DAYS", "PROSPECTIVE_DAYS")
    @ParameterizedTest
    fun `throws validation exception when creating a consecutive loop`(punishmentType: PunishmentType) {
      val sourceChargeNumber = reportedAdjudication.chargeNumber
      val target = activeAdditionalDaysReport("2", punishmentType, consecutiveTo = sourceChargeNumber)
      whenever(reportedAdjudicationRepository.findByChargeNumber("2")).thenReturn(target)

      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = sourceChargeNumber,
          listOf(PunishmentRequest(type = punishmentType, consecutiveChargeNumber = "2", duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining(
          "Charge $sourceChargeNumber cannot be consecutive to 2 because this would create a consecutive punishment loop. Check that you’re adding this charge to the correct adjudication.",
        )
    }

    @Test
    fun `does not mix additional and prospective days when checking for a loop`() {
      val sourceChargeNumber = reportedAdjudication.chargeNumber
      val target = activeAdditionalDaysReport("2", PunishmentType.ADDITIONAL_DAYS).also {
        it.addPunishment(
          Punishment(
            type = PunishmentType.PROSPECTIVE_DAYS,
            consecutiveToChargeNumber = sourceChargeNumber,
            schedule = mutableListOf(PunishmentSchedule(duration = 1)),
          ),
        )
      }
      whenever(reportedAdjudicationRepository.findByChargeNumber("2")).thenReturn(target)

      assertDoesNotThrow {
        punishmentsService.create(
          chargeNumber = sourceChargeNumber,
          listOf(
            PunishmentRequest(
              type = PunishmentType.ADDITIONAL_DAYS,
              consecutiveChargeNumber = "2",
              duration = 1,
            ),
          ),
        )
      }

      verify(reportedAdjudicationRepository, never()).findByChargeNumberForUpdate("2")
    }

    @Test
    fun `takes the prisoner mutex before locking the source charge`() {
      punishmentsService.create(
        chargeNumber = reportedAdjudication.chargeNumber,
        listOf(PunishmentRequest(type = PunishmentType.CAUTION)),
      )

      inOrder(reportedAdjudicationRepository) {
        verify(reportedAdjudicationRepository).findPrisonerNumberByChargeNumber(reportedAdjudication.chargeNumber)
        verify(reportedAdjudicationRepository).lockConsecutivePunishmentOperationsForPrisoner(
          reportedAdjudication.prisonerNumber,
        )
        verify(reportedAdjudicationRepository).findByChargeNumberForUpdate(reportedAdjudication.chargeNumber)
      }
    }

    @CsvSource("ADDITIONAL_DAYS", "PROSPECTIVE_DAYS")
    @ParameterizedTest
    fun `throws validation exception when consecutive to its own charge`(punishmentType: PunishmentType) {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = reportedAdjudication.chargeNumber,
          listOf(
            PunishmentRequest(
              type = punishmentType,
              consecutiveChargeNumber = reportedAdjudication.chargeNumber,
              duration = 1,
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("a punishment cannot be consecutive to its own charge ${reportedAdjudication.chargeNumber}")
    }

    @Test
    fun `rejects a consecutive target on a non additional days punishment`() {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = reportedAdjudication.chargeNumber,
          listOf(
            PunishmentRequest(
              type = PunishmentType.CONFINEMENT,
              consecutiveChargeNumber = "2",
              duration = 1,
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("only additional days punishments can be consecutive to another charge")
    }

    @Test
    fun `rejects a suspended consecutive additional days punishment`() {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = reportedAdjudication.chargeNumber,
          listOf(
            PunishmentRequest(
              type = PunishmentType.ADDITIONAL_DAYS,
              consecutiveChargeNumber = "2",
              suspendedUntil = LocalDate.now(),
              duration = 1,
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("a suspended additional days punishment cannot be consecutive to another charge")
    }

    @Test
    fun `rejects a nonexistent consecutive target`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber("missing")).thenReturn(null)

      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = reportedAdjudication.chargeNumber,
          listOf(
            PunishmentRequest(
              type = PunishmentType.ADDITIONAL_DAYS,
              consecutiveChargeNumber = "missing",
              duration = 1,
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("consecutive target charge missing does not exist")
    }

    @CsvSource("different-prisoner", "different-hearing", "different-type", "suspended", "quashed")
    @ParameterizedTest
    fun `rejects an ineligible consecutive target`(invalidCondition: String) {
      val target = activeAdditionalDaysReport("2", PunishmentType.ADDITIONAL_DAYS)
      when (invalidCondition) {
        "different-prisoner" -> target.prisonerNumber = "B12345"
        "different-hearing" -> target.hearings.first().dateTimeOfHearing =
          target.hearings.first().dateTimeOfHearing.plusDays(1)
        "different-type" -> {
          target.clearPunishments()
          target.addPunishment(
            Punishment(
              type = PunishmentType.PROSPECTIVE_DAYS,
              schedule = mutableListOf(PunishmentSchedule(duration = 1)),
            ),
          )
        }
        "suspended" -> {
          target.clearPunishments()
          target.addPunishment(
            Punishment(
              type = PunishmentType.ADDITIONAL_DAYS,
              suspendedUntil = LocalDate.now(),
              schedule = mutableListOf(PunishmentSchedule(duration = 1, suspendedUntil = LocalDate.now())),
            ),
          )
        }
        "quashed" -> {
          target.clearOutcomes()
          target.addOutcome(Outcome(code = OutcomeCode.QUASHED))
        }
      }
      whenever(reportedAdjudicationRepository.findByChargeNumber("2")).thenReturn(target)

      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = reportedAdjudication.chargeNumber,
          listOf(
            PunishmentRequest(
              type = PunishmentType.ADDITIONAL_DAYS,
              consecutiveChargeNumber = "2",
              duration = 1,
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining(
          "does not have a live, unsuspended ADDITIONAL_DAYS punishment for the same prisoner and hearing date",
        )
    }

    @Test
    fun `rejects a consecutive target that already has another live dependent`() {
      val target = activeAdditionalDaysReport("2", PunishmentType.ADDITIONAL_DAYS)
      val existingDependent = entityBuilder.reportedAdjudication(chargeNumber = "3")
      whenever(reportedAdjudicationRepository.findByChargeNumber(target.chargeNumber)).thenReturn(target)
      whenever(
        reportedAdjudicationRepository.findChargeProvedReportsWithActiveConsecutivePunishments(
          target.chargeNumber,
          listOf(PunishmentType.ADDITIONAL_DAYS.name),
        ),
      ).thenReturn(listOf(existingDependent))

      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = reportedAdjudication.chargeNumber,
          listOf(
            PunishmentRequest(
              type = PunishmentType.ADDITIONAL_DAYS,
              consecutiveChargeNumber = target.chargeNumber,
              duration = 1,
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("already has a live consecutive ADDITIONAL_DAYS dependent on 3")
    }

    @CsvSource("ADDITIONAL_DAYS", "PROSPECTIVE_DAYS")
    @ParameterizedTest
    fun `throws exception if not inad hearing `(punishmentType: PunishmentType) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.hearings.first().oicHearingType = OicHearingType.GOV
        },
      )

      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(PunishmentRequest(type = punishmentType, duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("Punishment $punishmentType is invalid as the punishment decision was not awarded by an independent adjudicator")
    }

    @CsvSource(
      "ADJOURNED", "REFER_POLICE", "REFER_INAD", "SCHEDULED", "UNSCHEDULED", "AWAITING_REVIEW", "PROSECUTION",
      "NOT_PROCEED", "DISMISSED", "REJECTED", "RETURNED", "REFER_GOV",
    )
    @ParameterizedTest
    fun `validation error - wrong status code - must be CHARGE_PROVED `(status: ReportedAdjudicationStatus) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also { it.status = status },
      )
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(PunishmentRequest(type = PunishmentType.REMOVAL_ACTIVITY, duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("status is not CHARGE_PROVED")
    }

    @Test
    fun `validation error - privilege missing sub type `() {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(PunishmentRequest(type = PunishmentType.PRIVILEGE, duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("subtype missing for type PRIVILEGE")
    }

    @Test
    fun `validation error - other privilege missing description `() {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(PunishmentRequest(type = PunishmentType.PRIVILEGE, privilegeType = PrivilegeType.OTHER, duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("description missing for type PRIVILEGE - sub type OTHER")
    }

    @Test
    fun `validation error - damages owed missing amount `() {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(PunishmentRequest(type = PunishmentType.DAMAGES_OWED, duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("amount missing for type DAMAGES_OWED")
    }

    @Test
    fun `validation error - earnings missing stoppage percentage `() {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(PunishmentRequest(type = PunishmentType.EARNINGS, duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("stoppage percentage missing for type EARNINGS")
    }

    @CsvSource("RESTRICTION_OF_SOCIAL_VISITS", "LOSS_OF_SOCIAL_VISITS")
    @ParameterizedTest
    fun `validation error - social visits punishment missing child under 18 answer`(type: PunishmentType) {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(PunishmentRequest(type = type, duration = 1, suspendedUntil = LocalDate.now())),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("hasChildUnder18 missing for social visits punishment")
    }

    @CsvSource("RESTRICTION_OF_SOCIAL_VISITS", "LOSS_OF_SOCIAL_VISITS")
    @ParameterizedTest
    fun `validation error - social visits punishments are not valid for youth adjudications`(type: PunishmentType) {
      reportedAdjudication.isYouthOffender = true

      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              type = type,
              hasChildUnder18 = false,
              duration = 1,
              startDate = LocalDate.now(),
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("social visits punishments are only valid for adult adjudications")
    }

    @Test
    fun `validation error - exclusion from associated work is not valid for youth adjudications`() {
      reportedAdjudication.isYouthOffender = true

      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(PunishmentRequest(type = PunishmentType.EXCLUSION_WORK, duration = 1, startDate = LocalDate.now(), endDate = LocalDate.now())),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("exclusion from associated work is only valid for adult adjudications")
    }

    @CsvSource(
      "RESTRICTION_OF_SOCIAL_VISITS, 0, 84",
      "RESTRICTION_OF_SOCIAL_VISITS, 85, 84",
      "LOSS_OF_SOCIAL_VISITS, 0, 27",
      "LOSS_OF_SOCIAL_VISITS, 28, 27",
    )
    @ParameterizedTest
    fun `validation error - social visits duration outside policy limit`(
      type: PunishmentType,
      duration: Int,
      maximumDuration: Int,
    ) {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              type = type,
              hasChildUnder18 = false,
              duration = duration,
              suspendedUntil = LocalDate.now(),
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("duration for $type must be between 1 and $maximumDuration days")
    }

    @CsvSource("RESTRICTION_OF_SOCIAL_VISITS", "LOSS_OF_SOCIAL_VISITS")
    @ParameterizedTest
    fun `validation error - active social visits dates do not match duration`(type: PunishmentType) {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              type = type,
              hasChildUnder18 = false,
              duration = 2,
              startDate = LocalDate.now(),
              endDate = LocalDate.now().plusDays(2),
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("social visits punishment dates must match its duration")
    }

    @CsvSource("RESTRICTION_OF_SOCIAL_VISITS", "LOSS_OF_SOCIAL_VISITS")
    @ParameterizedTest
    fun `validation error - active social visits punishment is missing its start date`(type: PunishmentType) {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              type = type,
              hasChildUnder18 = false,
              duration = 2,
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("missing start date for social visits punishment")
    }

    @CsvSource("RESTRICTION_OF_SOCIAL_VISITS", "LOSS_OF_SOCIAL_VISITS")
    @ParameterizedTest
    fun `validation error - suspended social visits punishment also has active dates`(type: PunishmentType) {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              type = type,
              hasChildUnder18 = false,
              duration = 2,
              startDate = LocalDate.now(),
              endDate = LocalDate.now().plusDays(1),
              suspendedUntil = LocalDate.now().plusMonths(1),
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("a suspended social visits punishment must not have start or end dates")
    }

    @CsvSource(
      "PRIVILEGE",
      "EARNINGS",
      "CONFINEMENT",
      "REMOVAL_ACTIVITY",
      "EXCLUSION_WORK",
      "EXTRA_WORK",
      "REMOVAL_WING",
    )
    @ParameterizedTest
    fun `validation error - not suspended missing start date `(type: PunishmentType) {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(getRequest(type = type, endDate = LocalDate.now())),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("missing start date for schedule")
    }

    @CsvSource(
      "PRIVILEGE",
      "EARNINGS",
      "CONFINEMENT",
      "REMOVAL_ACTIVITY",
      "EXCLUSION_WORK",
      "EXTRA_WORK",
      "REMOVAL_WING",
    )
    @ParameterizedTest
    fun `validation error - not suspended missing end date `(type: PunishmentType) {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(getRequest(type = type, startDate = LocalDate.now())),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("missing end date for schedule")
    }

    @CsvSource(
      "PRIVILEGE",
      "EARNINGS",
      "CONFINEMENT",
      "REMOVAL_ACTIVITY",
      "EXCLUSION_WORK",
      "EXTRA_WORK",
      "REMOVAL_WING",
    )
    @ParameterizedTest
    fun `validation error - suspended missing all schedule dates `(type: PunishmentType) {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(getRequest(type = type)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("missing all schedule data")
    }

    @CsvSource("CAUTION", "DAMAGES_OWED", "PAYBACK")
    @ParameterizedTest
    fun `validation error - punishment does not all rehab activities`(punishmentType: PunishmentType) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication().also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.hearings.first().oicHearingType = OicHearingType.GOV_YOI
        },
      )

      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              type = punishmentType,
              suspendedUntil = LocalDate.now(),
              damagesOwedAmount = 1.0,
              paybackNotes = "",
              endDate = LocalDate.now(),
              rehabilitativeActivities = listOf(RehabilitativeActivityRequest()),
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("punishment type does not support rehabilitative activities")
    }

    @Test
    fun `payback punishment should use charge proved hearing date as start date`() {
      val argumentCaptor = ArgumentCaptor.forClass(ReportedAdjudication::class.java)

      punishmentsService.create(
        chargeNumber = "1",
        listOf(
          PunishmentRequest(
            type = PunishmentType.PAYBACK,
            paybackNotes = "notes",
            duration = 1,
            endDate = LocalDate.now().plusDays(1),
          ),
        ),
      )

      verify(reportedAdjudicationRepository).save(argumentCaptor.capture())
      assertThat(argumentCaptor.value.getPunishments().first().getSchedule().first().startDate).isEqualTo(
        reportedAdjudication.getLatestHearing()!!.dateTimeOfHearing.toLocalDate(),
      )
      assertThat(argumentCaptor.value.getPunishments().first().paybackNotes).isEqualTo("notes")
    }

    @Test
    fun `creates a set of punishments `() {
      val argumentCaptor = ArgumentCaptor.forClass(ReportedAdjudication::class.java)
      whenever(reportedAdjudicationRepository.findByChargeNumber("999")).thenReturn(
        activeAdditionalDaysReport("999", PunishmentType.ADDITIONAL_DAYS),
      )

      val response = punishmentsService.create(
        chargeNumber = "1",
        listOf(
          PunishmentRequest(
            type = PunishmentType.PRIVILEGE,
            privilegeType = PrivilegeType.OTHER,
            otherPrivilege = "other",
            duration = 1,
            startDate = LocalDate.now(),
            endDate = LocalDate.now().plusDays(1),
          ),
          PunishmentRequest(
            type = PunishmentType.PROSPECTIVE_DAYS,
            duration = 1,
          ),
          PunishmentRequest(
            type = PunishmentType.ADDITIONAL_DAYS,
            consecutiveChargeNumber = "999",
            duration = 1,
          ),
          PunishmentRequest(
            type = PunishmentType.REMOVAL_WING,
            duration = 1,
            suspendedUntil = LocalDate.now(),
          ),
        ),
      )

      verify(reportedAdjudicationRepository).save(argumentCaptor.capture())

      val removalWing = argumentCaptor.value.getPunishments().first { it.type == PunishmentType.REMOVAL_WING }
      val additionalDays = argumentCaptor.value.getPunishments().first { it.type == PunishmentType.ADDITIONAL_DAYS }

      assertThat(removalWing.getSuspendedUntil()).isEqualTo(LocalDate.now())
      assertThat(additionalDays.consecutiveToChargeNumber).isEqualTo("999")

      assertThat(argumentCaptor.value.getPunishments().size).isEqualTo(4)
      assertThat(argumentCaptor.value.getPunishments().first()).isNotNull
      assertThat(argumentCaptor.value.getPunishments().first().type).isEqualTo(PunishmentType.PRIVILEGE)
      assertThat(argumentCaptor.value.getPunishments().first().privilegeType).isEqualTo(PrivilegeType.OTHER)
      assertThat(argumentCaptor.value.getPunishments().first().otherPrivilege).isEqualTo("other")
      assertThat(argumentCaptor.value.getPunishments().first().getSchedule().first()).isNotNull
      assertThat(argumentCaptor.value.getPunishments().first().getSchedule().first().startDate)
        .isEqualTo(LocalDate.now())
      assertThat(argumentCaptor.value.getPunishments().first().getSchedule().first().endDate)
        .isEqualTo(LocalDate.now().plusDays(1))
      assertThat(argumentCaptor.value.getPunishments().first().getSchedule().first().duration).isEqualTo(1)

      assertThat(response).isNotNull
      assertThat(response.lossOfVisitsChangeType).isNull()
      assertThat(response.supplementalLossOfVisitsEvents).isEmpty()
    }

    @Test
    fun `creates both social visits punishments and marks the visits event for publication`() {
      val startDate = LocalDate.now()
      val response = punishmentsService.create(
        chargeNumber = "1",
        listOf(
          PunishmentRequest(
            type = PunishmentType.RESTRICTION_OF_SOCIAL_VISITS,
            hasChildUnder18 = true,
            duration = 84,
            startDate = startDate,
          ),
          PunishmentRequest(
            type = PunishmentType.LOSS_OF_SOCIAL_VISITS,
            hasChildUnder18 = false,
            duration = 27,
            startDate = startDate,
          ),
        ),
      )

      assertThat(response.lossOfVisitsChangeType).isEqualTo(LossOfVisitsChangeType.AWARDED)
      assertThat(response.punishments).allSatisfy { assertThat(it.hasChildUnder18).isNotNull() }
      assertThat(reportedAdjudication.getPunishments().map { it.hasChildUnder18 }).containsExactly(true, false)
      assertThat(reportedAdjudication.getPunishments().map { it.latestSchedule().endDate })
        .containsExactly(startDate.plusDays(83), startDate.plusDays(26))
      assertThat(response.punishments.map { it.schedule.endDate })
        .containsExactly(startDate.plusDays(83), startDate.plusDays(26))
    }

    @Test
    fun `activated from charge is not found`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(reportedAdjudication)
      whenever(reportedAdjudicationRepository.findByChargeNumberIn(listOf("2"))).thenReturn(emptyList())

      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              id = 1,
              type = PunishmentType.PROSPECTIVE_DAYS,
              duration = 1,
              activatedFrom = "2",
            ),
          ),
        )
      }.isInstanceOf(EntityNotFoundException::class.java)
        .hasMessageContaining("activated from charge 2 not found")
    }

    @Test
    fun `activated from punishment not found `() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(reportedAdjudication)
      whenever(reportedAdjudicationRepository.findByChargeNumberIn(listOf("2"))).thenReturn(
        listOf(
          entityBuilder.reportedAdjudication(
            chargeNumber = "2",
          ),
        ),
      )

      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              id = 1,
              type = PunishmentType.PROSPECTIVE_DAYS,
              duration = 1,
              activatedFrom = "2",
            ),
          ),
        )
      }.isInstanceOf(EntityNotFoundException::class.java)
        .hasMessageContaining("suspended punishment not found")
    }

    @Test
    fun `validation error - punishments contains a caution and non applicable caution punishments`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(reportedAdjudication)

      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              id = 1,
              type = PunishmentType.CAUTION,
              duration = 1,
              activatedFrom = "2",
            ),
            PunishmentRequest(
              id = 1,
              type = PunishmentType.DAMAGES_OWED,
              duration = 1,
              activatedFrom = "2",
              damagesOwedAmount = 100.0,
            ),
            PunishmentRequest(
              id = 1,
              type = PunishmentType.REMOVAL_WING,
              duration = 1,
              activatedFrom = "2",
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("CAUTION can only include DAMAGES_OWED")
    }

    @Test
    fun `saves caution `() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(reportedAdjudication)
      val argumentCaptor = ArgumentCaptor.forClass(ReportedAdjudication::class.java)

      val response = punishmentsService.create(
        chargeNumber = "1",
        listOf(
          PunishmentRequest(
            id = 1,
            type = PunishmentType.CAUTION,
          ),
        ),
      )

      verify(reportedAdjudicationRepository).save(argumentCaptor.capture())

      val caution = argumentCaptor.value.getPunishments().first { it.type == PunishmentType.CAUTION }

      assertThat(caution).isNotNull
      assertThat(response).isNotNull
    }

    @Test
    fun `saves damages owed and caution `() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(reportedAdjudication)
      val argumentCaptor = ArgumentCaptor.forClass(ReportedAdjudication::class.java)

      val response = punishmentsService.create(
        chargeNumber = "1",
        listOf(
          PunishmentRequest(
            id = 1,
            type = PunishmentType.CAUTION,
          ),
          PunishmentRequest(
            id = 1,
            type = PunishmentType.DAMAGES_OWED,
            damagesOwedAmount = 100.0,
          ),
        ),
      )

      verify(reportedAdjudicationRepository).save(argumentCaptor.capture())

      val caution = argumentCaptor.value.getPunishments().first { it.type == PunishmentType.CAUTION }
      val damagesOwed = argumentCaptor.value.getPunishments().first { it.type == PunishmentType.DAMAGES_OWED }

      assertThat(caution).isNotNull
      assertThat(damagesOwed).isNotNull
      assertThat(damagesOwed.amount).isEqualTo(100.0)

      assertThat(argumentCaptor.value.getPunishments().size).isEqualTo(2)
      assertThat(response).isNotNull
    }

    @Test
    fun `exception is raised if no punishment id is provided for activation`() {
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              type = PunishmentType.PRIVILEGE,
              privilegeType = PrivilegeType.OTHER,
              otherPrivilege = "other",
              duration = 1,
              startDate = LocalDate.now(),
              endDate = LocalDate.now().plusDays(1),
              activatedFrom = "2",
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("Suspended punishment activation missing punishment id to activate")
    }

    @Test
    fun `validation error - rehabilitative activity requires suspended punishment `() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication().also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.hearings.first().oicHearingType = OicHearingType.GOV_YOI
        },
      )

      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              type = PunishmentType.PRIVILEGE,
              privilegeType = PrivilegeType.OTHER,
              otherPrivilege = "other",
              duration = 1,
              startDate = LocalDate.now(),
              endDate = LocalDate.now(),
              rehabilitativeActivities = listOf(RehabilitativeActivityRequest()),
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("only suspended punishments can have rehabilitative activities")
    }

    @CsvSource("INAD_ADULT", "INAD_YOI")
    @ParameterizedTest
    fun `validation error - rehabilitative activity needs to be a governor hearing `(oicHearingType: OicHearingType) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication().also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.hearings.first().oicHearingType = oicHearingType
        },
      )
      assertThatThrownBy {
        punishmentsService.create(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              type = PunishmentType.PRIVILEGE,
              privilegeType = PrivilegeType.OTHER,
              otherPrivilege = "other",
              duration = 1,
              suspendedUntil = LocalDate.now(),
              rehabilitativeActivities = listOf(RehabilitativeActivityRequest()),
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("only GOV can award rehabilitative activities")
    }

    @Test
    fun `saves a rehabilitative activity when user does not have all the details`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication().also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.hearings.first().oicHearingType = OicHearingType.GOV_YOI
        },
      )

      val argumentCaptor = ArgumentCaptor.forClass(ReportedAdjudication::class.java)

      punishmentsService.create(
        chargeNumber = "1",
        listOf(
          PunishmentRequest(
            type = PunishmentType.PRIVILEGE,
            privilegeType = PrivilegeType.OTHER,
            otherPrivilege = "other",
            duration = 1,
            suspendedUntil = LocalDate.now(),
            rehabilitativeActivities = listOf(
              RehabilitativeActivityRequest(),
            ),
          ),
        ),
      )

      verify(reportedAdjudicationRepository).save(argumentCaptor.capture())
      assertThat(argumentCaptor.value.getPunishments().first().rehabilitativeActivities).isNotEmpty
    }

    @Test
    fun `saves a rehabilitative activity when user has details`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication().also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.hearings.first().oicHearingType = OicHearingType.GOV_YOI
        },
      )

      val argumentCaptor = ArgumentCaptor.forClass(ReportedAdjudication::class.java)

      punishmentsService.create(
        chargeNumber = "1",
        listOf(
          PunishmentRequest(
            type = PunishmentType.PRIVILEGE,
            privilegeType = PrivilegeType.OTHER,
            otherPrivilege = "other",
            duration = 1,
            suspendedUntil = LocalDate.now(),
            rehabilitativeActivities = listOf(
              RehabilitativeActivityRequest(
                details = "details",
                monitor = "monitor",
                endDate = LocalDate.now(),
                totalSessions = 10,
              ),
            ),
          ),
        ),
      )

      verify(reportedAdjudicationRepository).save(argumentCaptor.capture())
      assertThat(
        argumentCaptor.value.getPunishments().first().rehabilitativeActivities.first().details,
      ).isEqualTo("details")
      assertThat(
        argumentCaptor.value.getPunishments().first().rehabilitativeActivities.first().monitor,
      ).isEqualTo("monitor")
      assertThat(
        argumentCaptor.value.getPunishments().first().rehabilitativeActivities.first().totalSessions,
      ).isEqualTo(10)
      assertThat(argumentCaptor.value.getPunishments().first().rehabilitativeActivities.first().endDate).isEqualTo(
        LocalDate.now(),
      )
    }
  }

  @Nested
  inner class UpdatePunishments {

    private val reportedAdjudication = entityBuilder.reportedAdjudication(dateTime = DATE_TIME_OF_INCIDENT)

    @BeforeEach
    fun `init`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.clearPunishments()
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.hearings.first().oicHearingType = OicHearingType.INAD_ADULT
          it.hearings.first().hearingOutcome = HearingOutcome(code = HearingOutcomeCode.COMPLETE, adjudicator = "")
          it.addOutcome(Outcome(code = OutcomeCode.CHARGE_PROVED))
          it.createdByUserId = "test"
          it.createDateTime = LocalDateTime.now()
        },
      )

      whenever(reportedAdjudicationRepository.save(any<ReportedAdjudication>())).thenReturn(reportedAdjudication)
    }

    @CsvSource("ADDITIONAL_DAYS", "PROSPECTIVE_DAYS")
    @ParameterizedTest
    fun `throws exception if not inad hearing `(punishmentType: PunishmentType) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.hearings.first().oicHearingType = OicHearingType.GOV
        },
      )

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(PunishmentRequest(type = punishmentType, duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("Punishment $punishmentType is invalid as the punishment decision was not awarded by an independent adjudicator")
    }

    @CsvSource(
      "ADJOURNED", "REFER_POLICE", "REFER_INAD", "SCHEDULED", "UNSCHEDULED", "AWAITING_REVIEW", "PROSECUTION",
      "NOT_PROCEED", "DISMISSED", "REJECTED", "RETURNED", "REFER_GOV",
    )
    @ParameterizedTest
    fun `validation error - wrong status code - must be CHARGE_PROVED `(status: ReportedAdjudicationStatus) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also { it.status = status },
      )
      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(PunishmentRequest(type = PunishmentType.REMOVAL_ACTIVITY, duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("status is not CHARGE_PROVED")
    }

    @Test
    fun `validation error - privilege missing sub type `() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.addPunishment(
            Punishment(
              id = 1,
              type = PunishmentType.PRIVILEGE,
              privilegeType = PrivilegeType.ASSOCIATION,
              schedule = mutableListOf(
                PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now()),
              ),
            ),
          )
        },
      )

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(PunishmentRequest(id = 1, type = PunishmentType.PRIVILEGE, duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("subtype missing for type PRIVILEGE")
    }

    @Test
    fun `validation error - other privilege missing description `() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.addPunishment(
            Punishment(
              id = 1,
              type = PunishmentType.PRIVILEGE,
              privilegeType = PrivilegeType.OTHER,
              otherPrivilege = "",
              schedule = mutableListOf(
                PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now()),
              ),
            ),
          )
        },
      )

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              id = 1,
              type = PunishmentType.PRIVILEGE,
              privilegeType = PrivilegeType.OTHER,
              duration = 1,
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("description missing for type PRIVILEGE - sub type OTHER")
    }

    @Test
    fun `validation error - earnings missing stoppage percentage `() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.addPunishment(
            Punishment(
              id = 1,
              type = PunishmentType.EARNINGS,
              stoppagePercentage = 10,
              schedule = mutableListOf(
                PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now()),
              ),
            ),
          )
        },
      )
      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(PunishmentRequest(id = 1, type = PunishmentType.EARNINGS, duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("stoppage percentage missing for type EARNINGS")
    }

    @CsvSource(
      "PRIVILEGE",
      "EARNINGS",
      "CONFINEMENT",
      "REMOVAL_ACTIVITY",
      "EXCLUSION_WORK",
      "EXTRA_WORK",
      "REMOVAL_WING",
    )
    @ParameterizedTest
    fun `validation error - not suspended missing start date `(type: PunishmentType) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.addPunishment(
            Punishment(
              id = 1,
              type = type,
              schedule = mutableListOf(
                PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now()),
              ),
            ),
          )
        },
      )
      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(getRequest(id = 1, type = type, endDate = LocalDate.now())),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("missing start date for schedule")
    }

    @CsvSource(
      "PRIVILEGE",
      "EARNINGS",
      "CONFINEMENT",
      "REMOVAL_ACTIVITY",
      "EXCLUSION_WORK",
      "EXTRA_WORK",
      "REMOVAL_WING",
    )
    @ParameterizedTest
    fun `validation error - not suspended missing end date `(type: PunishmentType) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.addPunishment(
            Punishment(
              id = 1,
              type = type,
              schedule = mutableListOf(
                PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now()),
              ),
            ),
          )
        },
      )
      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(
            getRequest(id = 1, type = type, startDate = LocalDate.now()),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("missing end date for schedule")
    }

    @CsvSource(
      "PRIVILEGE",
      "EARNINGS",
      "CONFINEMENT",
      "REMOVAL_ACTIVITY",
      "EXCLUSION_WORK",
      "EXTRA_WORK",
      "REMOVAL_WING",
    )
    @ParameterizedTest
    fun `validation error - suspended missing all schedule dates `(type: PunishmentType) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.addPunishment(
            Punishment(
              id = 1,
              type = type,
              schedule = mutableListOf(
                PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now()),
              ),
            ),
          )
        },
      )

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(getRequest(id = 1, type = type)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("missing all schedule data")
    }

    @CsvSource("PROSPECTIVE_DAYS", "ADDITIONAL_DAYS")
    @ParameterizedTest
    fun `throws validation exception when deleting a punishment linked to another report`(type: PunishmentType) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication(chargeNumber = "1").also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.addPunishment(
            Punishment(
              type = type,
              schedule = mutableListOf(PunishmentSchedule(duration = 10)),
            ),
          )
        },
      )

      whenever(
        reportedAdjudicationRepository.findChargeProvedReportsWithActiveConsecutivePunishments(
          "1",
          listOf(type.name),
        ),
      ).thenReturn(
        listOf(entityBuilder.reportedAdjudication(chargeNumber = "1234")),
      )

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          punishments = emptyList(),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("Unable to modify: $type is linked to another report")
    }

    @CsvSource("PROSPECTIVE_DAYS", "ADDITIONAL_DAYS")
    @ParameterizedTest
    fun `throws validation exception when amending a punishment to a non additional days type that is linked to another report `(
      type: PunishmentType,
    ) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication().also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.addPunishment(
            Punishment(
              id = 1,
              type = type,
              schedule = mutableListOf(PunishmentSchedule(duration = 10)),
            ),
          )
        },
      )

      whenever(
        reportedAdjudicationRepository.findChargeProvedReportsWithActiveConsecutivePunishments(
          "1",
          listOf(type.name),
        ),
      ).thenReturn(
        listOf(entityBuilder.reportedAdjudication(chargeNumber = "1234")),
      )

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          punishments = listOf(
            PunishmentRequest(
              id = 1,
              type = PunishmentType.EXTRA_WORK,
              duration = 10,
              suspendedUntil = LocalDate.now(),
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("Unable to modify: $type is linked to another report")
    }

    @CsvSource("PROSPECTIVE_DAYS", "ADDITIONAL_DAYS")
    @ParameterizedTest
    fun `throws validation exception if amended to suspended and linked to consecutive report`(type: PunishmentType) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication().also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.hearings.first().oicHearingType = OicHearingType.INAD_ADULT
          it.addPunishment(
            Punishment(
              id = 1,
              type = type,
              schedule = mutableListOf(PunishmentSchedule(duration = 10)),
            ),
          )
        },
      )

      whenever(
        reportedAdjudicationRepository.findChargeProvedReportsWithActiveConsecutivePunishments(
          "1",
          listOf(type.name),
        ),
      ).thenReturn(
        listOf(entityBuilder.reportedAdjudication(chargeNumber = "1234")),
      )

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          punishments = listOf(
            PunishmentRequest(id = 1, type = type, duration = 10, suspendedUntil = LocalDate.now()),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("Unable to modify: $type is linked to another report")
    }

    @CsvSource("PROSPECTIVE_DAYS", "ADDITIONAL_DAYS")
    @ParameterizedTest
    fun `throws validation exception if a linked additional days duration is amended`(type: PunishmentType) {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication().also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.hearings.first().oicHearingType = OicHearingType.INAD_ADULT
          it.addPunishment(
            Punishment(
              id = 1,
              type = type,
              schedule = mutableListOf(PunishmentSchedule(duration = 10)),
            ),
          )
        },
      )
      whenever(
        reportedAdjudicationRepository.findChargeProvedReportsWithActiveConsecutivePunishments(
          "1",
          listOf(type.name),
        ),
      ).thenReturn(listOf(entityBuilder.reportedAdjudication(chargeNumber = "1234")))

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          punishments = listOf(PunishmentRequest(id = 1, type = type, duration = 9)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("Unable to modify: $type is linked to another report")
    }

    @CsvSource("ADDITIONAL_DAYS", "PROSPECTIVE_DAYS")
    @ParameterizedTest
    fun `throws validation exception when updating to create a consecutive loop`(type: PunishmentType) {
      val source = activeAdditionalDaysReport("1", type)
      val target = activeAdditionalDaysReport("2", type, consecutiveTo = "1")
      whenever(reportedAdjudicationRepository.findByChargeNumber("1")).thenReturn(source)
      whenever(reportedAdjudicationRepository.findByChargeNumber("2")).thenReturn(target)

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          punishments = listOf(PunishmentRequest(type = type, consecutiveChargeNumber = "2", duration = 1)),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("Charge 1 cannot be consecutive to 2 because this would create a consecutive punishment loop. Check that you’re adding this charge to the correct adjudication.")
    }

    @Test
    fun `validation error - changing a youth punishment to exclusion from associated work`() {
      reportedAdjudication.isYouthOffender = true
      reportedAdjudication.addPunishment(
        Punishment(
          id = 1,
          type = PunishmentType.EXTRA_WORK,
          schedule = mutableListOf(PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now())),
        ),
      )

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(PunishmentRequest(id = 1, type = PunishmentType.EXCLUSION_WORK, duration = 1, suspendedUntil = LocalDate.now())),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("exclusion from associated work is only valid for adult adjudications")
    }

    @Test
    fun `existing exclusion from associated work on a youth charge can still be amended`() {
      reportedAdjudication.isYouthOffender = true
      reportedAdjudication.addPunishment(
        Punishment(
          id = 1,
          type = PunishmentType.EXCLUSION_WORK,
          schedule = mutableListOf(
            PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now())
              .also { it.createDateTime = DATE_TIME_OF_INCIDENT },
          ),
        ),
      )

      val response = punishmentsService.update(
        chargeNumber = "1",
        listOf(PunishmentRequest(id = 1, type = PunishmentType.EXCLUSION_WORK, duration = 2, suspendedUntil = LocalDate.now())),
      )

      assertThat(response.punishments.single().schedule.duration).isEqualTo(2)
    }

    @Test
    fun `throws exception if id for punishment is not located `() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.addPunishment(
            Punishment(
              id = 1,
              type = PunishmentType.CONFINEMENT,
              schedule = mutableListOf(
                PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now()),
              ),
            ),
          )
        },
      )

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              id = 2,
              type = PunishmentType.REMOVAL_ACTIVITY,
              duration = 1,
              suspendedUntil = LocalDate.now(),
            ),
          ),
        )
      }.isInstanceOf(EntityNotFoundException::class.java)
        .hasMessageContaining("Punishment 2 is not associated with ReportedAdjudication")
    }

    @Test
    fun `payback punishment should not overwrite the start date`() {
      val argumentCaptor = ArgumentCaptor.forClass(ReportedAdjudication::class.java)
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.addPunishment(
            Punishment(
              id = 1,
              type = PunishmentType.PAYBACK,
              schedule = mutableListOf(
                PunishmentSchedule(
                  id = 1,
                  duration = 1,
                  startDate = reportedAdjudication.getLatestHearing()!!.dateTimeOfHearing.toLocalDate(),
                ).also {
                  it.createDateTime = LocalDateTime.now()
                },
              ),
            ),
          )
        },
      )

      punishmentsService.update(
        chargeNumber = "1",
        listOf(
          PunishmentRequest(
            id = 1,
            type = PunishmentType.PAYBACK,
            paybackNotes = "notes",
            duration = 1,
            endDate = LocalDate.now().plusDays(2),
          ),
        ),
      )

      verify(reportedAdjudicationRepository).save(argumentCaptor.capture())
      argumentCaptor.value.getPunishments().first().getSchedule().forEach {
        assertThat(it.startDate).isEqualTo(reportedAdjudication.getLatestHearing()!!.dateTimeOfHearing.toLocalDate())
      }
      assertThat(argumentCaptor.value.getPunishments().first().paybackNotes).isEqualTo("notes")
    }

    @Test
    fun `update punishments `() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          mutableListOf(
            Punishment(
              id = 1,
              type = PunishmentType.CONFINEMENT,
              schedule = mutableListOf(
                PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now()).also {
                  it.createDateTime = LocalDateTime.now()
                },
              ),
            ),
            Punishment(
              id = 2,
              type = PunishmentType.EXCLUSION_WORK,
              schedule = mutableListOf(
                PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now()).also {
                  it.createDateTime = LocalDateTime.now()
                },
              ),
            ),
            Punishment(
              id = 3,
              type = PunishmentType.ADDITIONAL_DAYS,
              schedule = mutableListOf(
                PunishmentSchedule(id = 1, duration = 1).also {
                  it.createDateTime = LocalDateTime.now()
                },
              ),
            ),
            Punishment(
              id = 4,
              type = PunishmentType.REMOVAL_WING,
              schedule = mutableListOf(
                PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now().minusDays(1)).also {
                  it.createDateTime = LocalDateTime.now()
                },
              ),
            ),
          ).forEach { p -> it.addPunishment(p) }
        },
      )

      val argumentCaptor = ArgumentCaptor.forClass(ReportedAdjudication::class.java)
      val response = punishmentsService.update(
        chargeNumber = "1",
        listOf(
          PunishmentRequest(
            id = 1,
            type = PunishmentType.PRIVILEGE,
            privilegeType = PrivilegeType.OTHER,
            otherPrivilege = "other",
            duration = 1,
            startDate = LocalDate.now(),
            endDate = LocalDate.now().plusDays(1),
          ),
          PunishmentRequest(
            type = PunishmentType.PROSPECTIVE_DAYS,
            duration = 1,
          ),
          PunishmentRequest(
            id = 3,
            type = PunishmentType.ADDITIONAL_DAYS,
            duration = 3,
          ),
          PunishmentRequest(
            id = 4,
            type = PunishmentType.REMOVAL_WING,
            duration = 1,
            suspendedUntil = LocalDate.now(),
          ),
        ),
      )

      verify(reportedAdjudicationRepository).save(argumentCaptor.capture())

      assertThat(response).isNotNull
      assertThat(argumentCaptor.value.getPunishments().size).isEqualTo(4)

      val privilege = argumentCaptor.value.getPunishments().first { it.type == PunishmentType.PRIVILEGE }
      val additionalDays = argumentCaptor.value.getPunishments().first { it.type == PunishmentType.ADDITIONAL_DAYS }
      val prospectiveDays = argumentCaptor.value.getPunishments().first { it.type == PunishmentType.PROSPECTIVE_DAYS }
      val removalWing = argumentCaptor.value.getPunishments().first { it.type == PunishmentType.REMOVAL_WING }
      assertThat(argumentCaptor.value.getPunishments().firstOrNull { it.type == PunishmentType.EXCLUSION_WORK })

      assertThat(privilege.id).isNull()
      assertThat(additionalDays.id).isEqualTo(3)
      assertThat(additionalDays.getSchedule().size).isEqualTo(2)
      assertThat(prospectiveDays.getSchedule().size).isEqualTo(1)
      assertThat(removalWing.getSchedule().size).isEqualTo(2)
      assertThat(removalWing.getSuspendedUntil()).isEqualTo(LocalDate.now())
      assertThat(prospectiveDays.getSchedule().first().duration).isEqualTo(1)
      assertThat(privilege.getSchedule().first().startDate).isEqualTo(LocalDate.now())
      assertThat(privilege.getSchedule().first().endDate).isEqualTo(LocalDate.now().plusDays(1))
      assertThat(privilege.otherPrivilege).isEqualTo("other")
      assertThat(privilege.privilegeType).isEqualTo(PrivilegeType.OTHER)
      assertThat(response.lossOfVisitsChangeType).isNull()
      assertThat(response.supplementalLossOfVisitsEvents).isEmpty()
    }

    @Test
    fun `reducing a social visits punishment marks the visits event for publication`() {
      val startDate = LocalDate.now()
      reportedAdjudication.addPunishment(
        socialVisitsPunishment(
          duration = 84,
          startDate = startDate,
          endDate = startDate.plusDays(83),
        ),
      )

      val response = punishmentsService.update(
        chargeNumber = "1",
        punishments = listOf(
          PunishmentRequest(
            id = 1,
            type = PunishmentType.RESTRICTION_OF_SOCIAL_VISITS,
            hasChildUnder18 = true,
            duration = 28,
            startDate = startDate,
          ),
        ),
      )

      assertThat(response.lossOfVisitsChangeType).isEqualTo(LossOfVisitsChangeType.UPDATED)
      assertThat(response.punishments.single().schedule.duration).isEqualTo(28)
      response.toLossOfVisitsEvent(LossOfVisitsChangeType.UPDATED).details.visitsPunishments.single().also {
        assertThat(it.duration).isEqualTo(28)
        assertThat(it.startDate).isEqualTo(startDate)
        assertThat(it.endDate).isEqualTo(startDate.plusDays(27))
        assertThat(it.hasChildUnder18).isTrue()
      }
    }

    @Test
    fun `changing the child exemption answer marks the visits snapshot as updated`() {
      val startDate = LocalDate.now()
      reportedAdjudication.addPunishment(
        socialVisitsPunishment(
          duration = 28,
          startDate = startDate,
          endDate = startDate.plusDays(27),
        ),
      )

      val response = punishmentsService.update(
        chargeNumber = "1",
        punishments = listOf(
          PunishmentRequest(
            id = 1,
            type = PunishmentType.RESTRICTION_OF_SOCIAL_VISITS,
            hasChildUnder18 = false,
            duration = 28,
            startDate = startDate,
            endDate = startDate.plusDays(27),
          ),
        ),
      )

      assertThat(response.lossOfVisitsChangeType).isEqualTo(LossOfVisitsChangeType.UPDATED)
      assertThat(response.toLossOfVisitsEvent(LossOfVisitsChangeType.UPDATED).details.visitsPunishments.single().hasChildUnder18).isFalse()
    }

    @Test
    fun `unchanged social visits punishment does not mark the visits event for publication`() {
      val startDate = LocalDate.now()
      reportedAdjudication.addPunishment(
        socialVisitsPunishment(
          duration = 28,
          startDate = startDate,
          endDate = startDate.plusDays(27),
        ),
      )

      val response = punishmentsService.update(
        chargeNumber = "1",
        punishments = listOf(
          PunishmentRequest(
            id = 1,
            type = PunishmentType.RESTRICTION_OF_SOCIAL_VISITS,
            hasChildUnder18 = true,
            duration = 28,
            startDate = startDate,
          ),
        ),
      )

      assertThat(response.lossOfVisitsChangeType).isNull()
    }

    @Test
    fun `removing a social visits punishment marks the visits event for publication`() {
      reportedAdjudication.addPunishment(
        socialVisitsPunishment(
          duration = 28,
          startDate = LocalDate.now(),
          endDate = LocalDate.now().plusDays(27),
        ),
      )

      val response = punishmentsService.update(chargeNumber = "1", punishments = emptyList())

      assertThat(response.lossOfVisitsChangeType).isEqualTo(LossOfVisitsChangeType.REMOVED)
      assertThat(response.punishments).isEmpty()
      assertThat(response.toLossOfVisitsEvent(LossOfVisitsChangeType.REMOVED).details.visitsPunishments).isEmpty()
    }

    @Test
    fun `activated from charge is not found `() {
      whenever(reportedAdjudicationRepository.findByChargeNumber("1")).thenReturn(
        reportedAdjudication.also {
          it.addPunishment(
            Punishment(
              id = 1,
              type = PunishmentType.PROSPECTIVE_DAYS,
              schedule = mutableListOf(PunishmentSchedule(duration = 1)),
            ),
          )
        },
      )

      whenever(reportedAdjudicationRepository.findByChargeNumberIn(listOf("2"))).thenReturn(emptyList())

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              id = 10,
              type = PunishmentType.PROSPECTIVE_DAYS,
              duration = 1,
              activatedFrom = "2",
            ),
          ),
        )
      }.isInstanceOf(EntityNotFoundException::class.java)
        .hasMessageContaining("activated from charge 2 not found")
    }

    @Test
    fun `activated from punishment not found `() {
      whenever(reportedAdjudicationRepository.findByChargeNumber("1")).thenReturn(
        reportedAdjudication.also {
          it.addPunishment(
            Punishment(
              id = 1,
              type = PunishmentType.PROSPECTIVE_DAYS,
              schedule = mutableListOf(PunishmentSchedule(duration = 1)),
            ),
          )
        },
      )

      whenever(reportedAdjudicationRepository.findByChargeNumberIn(listOf("2"))).thenReturn(
        listOf(
          entityBuilder.reportedAdjudication(
            chargeNumber = "2",
          ),
        ),
      )

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              id = 10,
              type = PunishmentType.PROSPECTIVE_DAYS,
              duration = 1,
              activatedFrom = "2",
            ),
          ),
        )
      }.isInstanceOf(EntityNotFoundException::class.java)
        .hasMessageContaining("suspended punishment not found")
    }

    @Test
    fun `validation error - punishments contains a caution and non applicable caution punishments`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(reportedAdjudication)

      assertThatThrownBy {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              id = 1,
              type = PunishmentType.CAUTION,
              duration = 1,
              activatedFrom = "2",
            ),
            PunishmentRequest(
              id = 1,
              type = PunishmentType.DAMAGES_OWED,
              duration = 1,
              activatedFrom = "2",
              damagesOwedAmount = 100.0,
            ),
            PunishmentRequest(
              id = 1,
              type = PunishmentType.REMOVAL_WING,
              duration = 1,
              activatedFrom = "2",
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("CAUTION can only include DAMAGES_OWED")
    }

    @Test
    fun `changing a punishment from consecutive to concurrent removes the consecutive to charge`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber("12345")).thenReturn(
        reportedAdjudication.also {
          it.clearPunishments()
          it.addPunishment(
            Punishment(
              id = 1,
              type = PunishmentType.ADDITIONAL_DAYS,
              consecutiveToChargeNumber = "1234",
              schedule = mutableListOf(PunishmentSchedule(duration = 1)),
            ),
          )
        },
      )
      val response = punishmentsService.update(
        chargeNumber = "12345",
        punishments =
        listOf(
          PunishmentRequest(id = 1, type = PunishmentType.ADDITIONAL_DAYS, duration = 1),
        ),
      )

      assertThat(response.punishments.first().consecutiveChargeNumber).isNull()
    }

    @Test
    fun `changing damages owed amount updates new amount`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber("12345")).thenReturn(
        reportedAdjudication.also {
          it.clearPunishments()
          it.addPunishment(
            Punishment(
              id = 1,
              type = PunishmentType.DAMAGES_OWED,
              amount = 100.0,
              schedule = mutableListOf(PunishmentSchedule(duration = 1)),
            ),
          )
        },
      )
      val response = punishmentsService.update(
        chargeNumber = "12345",
        punishments =
        listOf(
          PunishmentRequest(id = 1, type = PunishmentType.DAMAGES_OWED, damagesOwedAmount = 99.9),
        ),
      )

      assertThat(response.punishments.first().damagesOwedAmount).isEqualTo(99.9)
    }

    @Test
    fun `update a punishment and overwrites all rehab activities`() {
      val argumentCaptor = ArgumentCaptor.forClass(ReportedAdjudication::class.java)

      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        reportedAdjudication.also {
          it.hearings.first().oicHearingType = OicHearingType.GOV_YOI
          it.addPunishment(
            Punishment(
              id = 1,
              type = PunishmentType.CONFINEMENT,
              rehabilitativeActivities = mutableListOf(
                RehabilitativeActivity(),
                RehabilitativeActivity(),
                RehabilitativeActivity(),
              ),
              schedule = mutableListOf(
                PunishmentSchedule(id = 1, duration = 1, suspendedUntil = LocalDate.now()).also {
                  it.createDateTime = LocalDateTime.now()
                },
              ),
            ),
          )
        },
      )

      punishmentsService.update(
        chargeNumber = "1",
        listOf(
          PunishmentRequest(
            id = 1,
            type = PunishmentType.CONFINEMENT,
            duration = 1,
            suspendedUntil = LocalDate.now(),
            rehabilitativeActivities = listOf(RehabilitativeActivityRequest(), RehabilitativeActivityRequest(id = 1)),
          ),
        ),
      )
      verify(reportedAdjudicationRepository).save(argumentCaptor.capture())
      assertThat(argumentCaptor.value.getPunishments().first().rehabilitativeActivities).isNotEmpty
      assertThat(argumentCaptor.value.getPunishments().first().rehabilitativeActivities.size).isEqualTo(2)
    }

    @Test
    fun `validation error should not be thrown - rehabilitative activity requires suspended punishment `() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication().also {
          it.status = ReportedAdjudicationStatus.CHARGE_PROVED
          it.hearings.first().oicHearingType = OicHearingType.GOV_YOI
          it.addPunishment(
            Punishment(
              id = 1,
              type = PunishmentType.PRIVILEGE,
              privilegeType = PrivilegeType.TV,
              rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
              rehabCompleted = true,
              schedule =
              mutableListOf(PunishmentSchedule(duration = 1, startDate = LocalDate.now(), endDate = LocalDate.now())),
            ),
          )
        },
      )

      assertDoesNotThrow {
        punishmentsService.update(
          chargeNumber = "1",
          listOf(
            PunishmentRequest(
              id = 1,
              type = PunishmentType.PRIVILEGE,
              privilegeType = PrivilegeType.TV,
              duration = 1,
              startDate = LocalDate.now(),
              endDate = LocalDate.now(),
              rehabilitativeActivities = listOf(RehabilitativeActivityRequest()),
            ),
          ),
        )
      }
    }
  }

  @Nested
  inner class ActivatePunishmentsV2 {

    private val punishmentsServiceV2 = PunishmentsService(
      reportedAdjudicationRepository,
      offenceCodeLookupService,
      authenticationFacade,
    )

    private val currentCharge = entityBuilder.reportedAdjudication(chargeNumber = "12345").also {
      it.status = ReportedAdjudicationStatus.CHARGE_PROVED
      it.clearPunishments()
      it.hearings.first().oicHearingType = OicHearingType.INAD_ADULT
    }

    private val reportToActivateFrom = entityBuilder.reportedAdjudication(chargeNumber = "activated").also {
      it.status = ReportedAdjudicationStatus.CHARGE_PROVED
      it.clearPunishments()
      it.addPunishment(
        Punishment(
          id = 1,
          type = PunishmentType.ADDITIONAL_DAYS,
          suspendedUntil = LocalDate.now(),
          schedule =
          mutableListOf(
            PunishmentSchedule(id = 1, duration = 10, suspendedUntil = LocalDate.now())
              .also { s -> s.createDateTime = LocalDateTime.now() },
          ),
        ),
      )
      it.addPunishment(
        Punishment(
          id = 2,
          type = PunishmentType.CONFINEMENT,
          suspendedUntil = LocalDate.now(),
          schedule =
          mutableListOf(
            PunishmentSchedule(id = 1, duration = 10, suspendedUntil = LocalDate.now())
              .also { s -> s.createDateTime = LocalDateTime.now() },
          ),
        ),
      )
    }

    @Test
    fun `activated suspended punishments are not persisted (cloned) and the parent record is updated instead`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber("12345")).thenReturn(currentCharge)
      whenever(reportedAdjudicationRepository.findByChargeNumberIn(listOf("activated"))).thenReturn(
        listOf(reportToActivateFrom),
      )
      whenever(reportedAdjudicationRepository.save(any<ReportedAdjudication>())).thenReturn(currentCharge)

      val response = punishmentsServiceV2.create(
        chargeNumber = "12345",
        punishments = listOf(
          PunishmentRequest(id = 1, type = PunishmentType.ADDITIONAL_DAYS, duration = 10, activatedFrom = "activated"),
          PunishmentRequest(
            id = 2,
            type = PunishmentType.CONFINEMENT,
            duration = 10,
            startDate = LocalDate.now(),
            endDate = LocalDate.now().plusDays(10),
            activatedFrom = "activated",
          ),
        ),
      )

      assertThat(currentCharge.getPunishments()).isEmpty()
      val ada = reportToActivateFrom.getPunishments().first { it.id == 1L }
      val cc = reportToActivateFrom.getPunishments().first { it.id == 2L }
      assertThat(ada.getSuspendedUntil()).isNull()
      assertThat(cc.getSuspendedUntil()).isNull()
      assertThat(ada.activatedByChargeNumber).isEqualTo(currentCharge.chargeNumber)
      assertThat(cc.activatedByChargeNumber).isEqualTo(currentCharge.chargeNumber)
      assertThat(cc.getSchedule().first { it.id == null }.startDate).isEqualTo(LocalDate.now())
      assertThat(ada.getSchedule().first { it.id == null }.startDate).isNull()
      assertThat(ada.getSchedule().first { it.id == null }.endDate).isNull()
      assertThat(ada.getSchedule().first { it.id == null }.suspendedUntil).isNull()
      assertThat(cc.getSchedule().first { it.id == null }.suspendedUntil).isNull()
      assertThat(cc.getSchedule().first { it.id == null }.endDate).isEqualTo(LocalDate.now().plusDays(10))

      assertThat(response.suspendedPunishmentEvents!!.size).isEqualTo(1)
      assertThat(response.suspendedPunishmentEvents!!.first()).isEqualTo(
        SuspendedPunishmentEvent(
          chargeNumber = reportToActivateFrom.chargeNumber,
          agencyId = reportToActivateFrom.originatingAgencyId,
          status = reportToActivateFrom.status,
        ),
      )
    }

    @Test
    fun `update activated suspended punishments are not persisted (cloned) and the parent record is updated instead`() {
      reportToActivateFrom.also {
        // ensure this is not updated again
        it.getPunishments().first { p -> p.id == 2L }.activatedByChargeNumber = "activated"
      }

      whenever(reportedAdjudicationRepository.findByChargeNumber("12345")).thenReturn(currentCharge)
      whenever(reportedAdjudicationRepository.findByChargeNumberIn(listOf("activated"))).thenReturn(
        listOf(reportToActivateFrom),
      )
      whenever(reportedAdjudicationRepository.save(any<ReportedAdjudication>())).thenReturn(currentCharge)

      val response = punishmentsServiceV2.update(
        chargeNumber = "12345",
        punishments = listOf(
          PunishmentRequest(id = 1, type = PunishmentType.ADDITIONAL_DAYS, duration = 10, activatedFrom = "activated"),
          PunishmentRequest(
            id = 2,
            type = PunishmentType.CONFINEMENT,
            duration = 10,
            startDate = LocalDate.now(),
            endDate = LocalDate.now().plusDays(10),
            activatedFrom = "activated",
          ),
        ),
      )

      assertThat(currentCharge.getPunishments()).isEmpty()
      val ada = reportToActivateFrom.getPunishments().first { it.id == 1L }
      val cc = reportToActivateFrom.getPunishments().first { it.id == 2L }
      assertThat(cc.getSchedule().size).isEqualTo(1)
      assertThat(ada.getSuspendedUntil()).isNull()
      assertThat(ada.activatedByChargeNumber).isEqualTo(currentCharge.chargeNumber)
      assertThat(ada.getSchedule().first { it.id == null }.startDate).isNull()
      assertThat(ada.getSchedule().first { it.id == null }.endDate).isNull()
      assertThat(ada.getSchedule().first { it.id == null }.suspendedUntil).isNull()

      assertThat(response.suspendedPunishmentEvents!!.size).isEqualTo(1)
      assertThat(response.suspendedPunishmentEvents!!.first()).isEqualTo(
        SuspendedPunishmentEvent(
          chargeNumber = reportToActivateFrom.chargeNumber,
          agencyId = reportToActivateFrom.originatingAgencyId,
          status = reportToActivateFrom.status,
        ),
      )
    }

    @Test
    fun `deactivated suspended punishments are not persisted (cloned) and the parent record is updated instead`() {
      // need to activate them.
      reportToActivateFrom.also {
        it.getPunishments().forEach {
          it.activatedByChargeNumber = currentCharge.chargeNumber
          it.addSchedule(
            PunishmentSchedule(
              id = 2,
              startDate = LocalDate.now(),
              endDate = LocalDate.now(),
              duration = 10,
            ).also { s ->
              s.createDateTime = LocalDateTime.now().plusDays(1)
            },
          )
        }
      }
      whenever(reportedAdjudicationRepository.findByChargeNumber("12345")).thenReturn(currentCharge)
      whenever(reportedAdjudicationRepository.findByPunishmentsActivatedByChargeNumber("12345")).thenReturn(
        listOf(reportToActivateFrom),
      )
      whenever(reportedAdjudicationRepository.save(any<ReportedAdjudication>())).thenReturn(currentCharge)

      val response = punishmentsServiceV2.update(
        chargeNumber = "12345",
        punishments = listOf(
          PunishmentRequest(
            type = PunishmentType.EXCLUSION_WORK,
            duration = 10,
            startDate = LocalDate.now(),
            endDate = LocalDate.now(),
          ),
        ),
      )
      assertThat(currentCharge.getPunishments().size).isEqualTo(1)
      val ada = reportToActivateFrom.getPunishments().first { it.id == 1L }
      val cc = reportToActivateFrom.getPunishments().first { it.id == 2L }
      assertThat(ada.getSuspendedUntil()).isEqualTo(LocalDate.now())
      assertThat(cc.getSuspendedUntil()).isEqualTo(LocalDate.now())
      assertThat(ada.activatedByChargeNumber).isNull()
      assertThat(cc.activatedByChargeNumber).isNull()
      assertThat(ada.latestSchedule().startDate).isNull()
      assertThat(ada.latestSchedule().endDate).isNull()
      assertThat(ada.latestSchedule().suspendedUntil).isEqualTo(LocalDate.now())
      assertThat(cc.latestSchedule().startDate).isNull()
      assertThat(cc.latestSchedule().endDate).isNull()
      assertThat(cc.latestSchedule().suspendedUntil).isEqualTo(LocalDate.now())

      assertThat(response.suspendedPunishmentEvents!!.size).isEqualTo(1)
      assertThat(response.suspendedPunishmentEvents!!.first()).isEqualTo(
        SuspendedPunishmentEvent(
          chargeNumber = reportToActivateFrom.chargeNumber,
          agencyId = reportToActivateFrom.originatingAgencyId,
          status = reportToActivateFrom.status,
        ),
      )
    }

    @Test
    fun `does not deactivate an activated additional days punishment used by a consecutive charge`() {
      reportToActivateFrom.also {
        it.getPunishments().forEach { punishment ->
          punishment.activatedByChargeNumber = currentCharge.chargeNumber
          punishment.addSchedule(
            PunishmentSchedule(
              id = 2,
              startDate = LocalDate.now(),
              endDate = LocalDate.now(),
              duration = 10,
            ).also { schedule -> schedule.createDateTime = LocalDateTime.now().plusDays(1) },
          )
        }
      }
      whenever(reportedAdjudicationRepository.findByChargeNumber("12345")).thenReturn(currentCharge)
      whenever(reportedAdjudicationRepository.findByPunishmentsActivatedByChargeNumber("12345")).thenReturn(
        listOf(reportToActivateFrom),
      )
      whenever(
        reportedAdjudicationRepository.findChargeProvedReportsWithActiveConsecutivePunishments(
          "activated",
          listOf(PunishmentType.ADDITIONAL_DAYS.name),
        ),
      ).thenReturn(listOf(entityBuilder.reportedAdjudication(chargeNumber = "dependent")))

      assertThatThrownBy {
        punishmentsServiceV2.update(
          chargeNumber = "12345",
          punishments = listOf(
            PunishmentRequest(
              type = PunishmentType.EXCLUSION_WORK,
              duration = 10,
              startDate = LocalDate.now(),
              endDate = LocalDate.now(),
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessage("Unable to deactivate: ADDITIONAL_DAYS on activated is linked to another report")

      reportToActivateFrom.getPunishments().first { it.type == PunishmentType.ADDITIONAL_DAYS }.also {
        assertThat(it.getSuspendedUntil()).isNull()
        assertThat(it.activatedByChargeNumber).isEqualTo(currentCharge.chargeNumber)
      }
    }

    @Test
    fun `allows one update to remove its own consecutive link and deactivate its activated punishment`() {
      currentCharge.addPunishment(
        Punishment(
          id = 3,
          type = PunishmentType.ADDITIONAL_DAYS,
          consecutiveToChargeNumber = reportToActivateFrom.chargeNumber,
          schedule = mutableListOf(PunishmentSchedule(duration = 5)),
        ),
      )
      reportToActivateFrom.getPunishments().first { it.type == PunishmentType.ADDITIONAL_DAYS }.also {
        it.activatedByChargeNumber = currentCharge.chargeNumber
        it.addSchedule(
          PunishmentSchedule(
            id = 2,
            startDate = LocalDate.now(),
            endDate = LocalDate.now().plusDays(9),
            duration = 10,
          ).also { schedule -> schedule.createDateTime = LocalDateTime.now().plusDays(1) },
        )
      }
      whenever(reportedAdjudicationRepository.findByChargeNumber(currentCharge.chargeNumber)).thenReturn(currentCharge)
      whenever(
        reportedAdjudicationRepository.findByPunishmentsActivatedByChargeNumber(currentCharge.chargeNumber),
      ).thenReturn(listOf(reportToActivateFrom))
      whenever(
        reportedAdjudicationRepository.findChargeProvedReportsWithActiveConsecutivePunishments(
          reportToActivateFrom.chargeNumber,
          listOf(PunishmentType.ADDITIONAL_DAYS.name),
        ),
      ).thenReturn(listOf(currentCharge))
      whenever(reportedAdjudicationRepository.save(currentCharge)).thenReturn(currentCharge)

      punishmentsServiceV2.update(currentCharge.chargeNumber, punishments = emptyList())

      val restoredPunishment = reportToActivateFrom.getPunishments()
        .first { it.type == PunishmentType.ADDITIONAL_DAYS }
      assertThat(restoredPunishment.activatedByChargeNumber).isNull()
      assertThat(restoredPunishment.getSchedule()).hasSize(1)
      assertThat(currentCharge.getPunishments()).isEmpty()
    }

    @Test
    fun `activating a suspended visits punishment emits the updated snapshot for its original charge`() {
      val startDate = LocalDate.now()
      val visitsReport = entityBuilder.reportedAdjudication(chargeNumber = "visits-charge").also { report ->
        report.status = ReportedAdjudicationStatus.CHARGE_PROVED
        report.clearPunishments()
        report.addPunishment(
          Punishment(
            id = 3,
            type = PunishmentType.LOSS_OF_SOCIAL_VISITS,
            hasChildUnder18 = false,
            suspendedUntil = startDate.plusDays(30),
            schedule = mutableListOf(
              PunishmentSchedule(
                id = 3,
                duration = 10,
                suspendedUntil = startDate.plusDays(30),
              ).also { it.createDateTime = LocalDateTime.now() },
            ),
          ),
        )
      }
      whenever(reportedAdjudicationRepository.findByChargeNumber("12345")).thenReturn(currentCharge)
      whenever(reportedAdjudicationRepository.findByChargeNumberIn(listOf("visits-charge"))).thenReturn(listOf(visitsReport))
      whenever(reportedAdjudicationRepository.save(any<ReportedAdjudication>())).thenReturn(currentCharge)

      val response = punishmentsServiceV2.create(
        chargeNumber = "12345",
        punishments = listOf(
          PunishmentRequest(
            id = 3,
            type = PunishmentType.LOSS_OF_SOCIAL_VISITS,
            hasChildUnder18 = false,
            duration = 10,
            startDate = startDate,
            endDate = startDate.plusDays(9),
            activatedFrom = "visits-charge",
          ),
        ),
      )

      assertThat(response.lossOfVisitsChangeType).isNull()
      response.supplementalLossOfVisitsEvents.single().also { event ->
        assertThat(event.chargeNumber).isEqualTo("visits-charge")
        assertThat(event.details.changeType).isEqualTo(LossOfVisitsChangeType.UPDATED)
        event.details.visitsPunishments.single().also {
          assertThat(it.startDate).isEqualTo(startDate)
          assertThat(it.endDate).isEqualTo(startDate.plusDays(9))
          assertThat(it.suspendedUntil).isNull()
          assertThat(it.activatedByChargeNumber).isEqualTo("12345")
        }
      }
    }

    @CsvSource(
      "LOSS_OF_SOCIAL_VISITS, true, 10, 'punishment type does not match suspended punishment 3'",
      "RESTRICTION_OF_SOCIAL_VISITS, true, 9, 'duration does not match suspended social visits punishment 3'",
      "RESTRICTION_OF_SOCIAL_VISITS, false, 10, 'hasChildUnder18 does not match suspended social visits punishment 3'",
    )
    @ParameterizedTest
    fun `rejects activation when requested details differ from the suspended visits punishment`(
      requestedType: PunishmentType,
      hasChildUnder18: Boolean,
      duration: Int,
      expectedMessage: String,
    ) {
      val startDate = LocalDate.now()
      val visitsReport = entityBuilder.reportedAdjudication(chargeNumber = "visits-charge").also { report ->
        report.status = ReportedAdjudicationStatus.CHARGE_PROVED
        report.clearPunishments()
        report.addPunishment(
          Punishment(
            id = 3,
            type = PunishmentType.RESTRICTION_OF_SOCIAL_VISITS,
            hasChildUnder18 = true,
            suspendedUntil = startDate.plusDays(30),
            schedule = mutableListOf(
              PunishmentSchedule(
                id = 3,
                duration = 10,
                suspendedUntil = startDate.plusDays(30),
              ).also { it.createDateTime = LocalDateTime.now() },
            ),
          ),
        )
      }
      whenever(reportedAdjudicationRepository.findByChargeNumber("12345")).thenReturn(currentCharge)
      whenever(reportedAdjudicationRepository.findByChargeNumberIn(listOf("visits-charge"))).thenReturn(listOf(visitsReport))

      assertThatThrownBy {
        punishmentsServiceV2.create(
          chargeNumber = "12345",
          punishments = listOf(
            PunishmentRequest(
              id = 3,
              type = requestedType,
              hasChildUnder18 = hasChildUnder18,
              duration = duration,
              startDate = startDate,
              activatedFrom = "visits-charge",
            ),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining(expectedMessage)
    }

    @Test
    fun `deactivating a visits punishment emits its restored suspended snapshot for the original charge`() {
      val today = LocalDate.now()
      val visitsReport = entityBuilder.reportedAdjudication(chargeNumber = "visits-charge").also { report ->
        report.status = ReportedAdjudicationStatus.CHARGE_PROVED
        report.clearPunishments()
        report.addPunishment(
          Punishment(
            id = 3,
            type = PunishmentType.RESTRICTION_OF_SOCIAL_VISITS,
            hasChildUnder18 = true,
            activatedByChargeNumber = "12345",
            schedule = mutableListOf(
              PunishmentSchedule(id = 3, duration = 28, suspendedUntil = today.plusDays(30)).also {
                it.createDateTime = LocalDateTime.now()
              },
              PunishmentSchedule(id = 4, duration = 28, startDate = today, endDate = today.plusDays(27)).also {
                it.createDateTime = LocalDateTime.now().plusSeconds(1)
              },
            ),
          ),
        )
      }
      whenever(reportedAdjudicationRepository.findByChargeNumber("12345")).thenReturn(currentCharge)
      whenever(reportedAdjudicationRepository.findByPunishmentsActivatedByChargeNumber("12345")).thenReturn(listOf(visitsReport))
      whenever(reportedAdjudicationRepository.save(any<ReportedAdjudication>())).thenReturn(currentCharge)

      val response = punishmentsServiceV2.update(
        chargeNumber = "12345",
        punishments = listOf(
          PunishmentRequest(
            type = PunishmentType.EXCLUSION_WORK,
            duration = 1,
            startDate = today,
            endDate = today,
          ),
        ),
      )

      response.supplementalLossOfVisitsEvents.single().details.also { details ->
        assertThat(details.changeType).isEqualTo(LossOfVisitsChangeType.UPDATED)
        details.visitsPunishments.single().also {
          assertThat(it.startDate).isNull()
          assertThat(it.endDate).isNull()
          assertThat(it.suspendedUntil).isEqualTo(today.plusDays(30))
          assertThat(it.activatedByChargeNumber).isNull()
        }
      }
    }
  }

  @Nested
  inner class CompleteRehabilitativeActivity {

    @BeforeEach
    fun `init`() {
      whenever(reportedAdjudicationRepository.save(any<ReportedAdjudication>())).thenReturn(entityBuilder.reportedAdjudication())
    }

    @Test
    fun `throws exception if punishment id is not found`() {
      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication(chargeNumber = "1"),
      )

      assertThatThrownBy {
        punishmentsService.completeRehabilitativeActivity(
          chargeNumber = "1",
          punishmentId = 1,
          completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(completed = true),
        )
      }.isInstanceOf(EntityNotFoundException::class.java)
        .hasMessageContaining("Punishment 1 is not associated with ReportedAdjudication")
    }

    @Test
    fun `throws exception if punishment has no rehabilitative activities`() {
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.CONFINEMENT,
        schedule = mutableListOf(PunishmentSchedule(suspendedUntil = LocalDate.now(), duration = 10)),
      )

      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication(chargeNumber = "1").also {
          it.addPunishment(punishment)
        },
      )

      assertThatThrownBy {
        punishmentsService.completeRehabilitativeActivity(
          chargeNumber = "1",
          punishmentId = 1,
          completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(
            completed = false,
            outcome = NotCompletedOutcome.PARTIAL_ACTIVATE,
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("punishment 1 on charge 1 has no rehabilitative activities")
    }

    @Test
    fun `throws exception - completed false missing outcome `() {
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.CONFINEMENT,
        rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
        schedule = mutableListOf(PunishmentSchedule(suspendedUntil = LocalDate.now(), duration = 10)),
      )

      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication(chargeNumber = "1").also {
          it.addPunishment(punishment)
        },
      )

      assertThatThrownBy {
        punishmentsService.completeRehabilitativeActivity(
          chargeNumber = "1",
          punishmentId = 1,
          completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(completed = false),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("completed false needs outcome")
    }

    @Test
    fun `throws exception if partial activate missing days`() {
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.CONFINEMENT,
        rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
        schedule = mutableListOf(PunishmentSchedule(suspendedUntil = LocalDate.now(), duration = 10)),
      )

      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication(chargeNumber = "2").also {
          it.addPunishment(punishment)
        },
      )

      assertThatThrownBy {
        punishmentsService.completeRehabilitativeActivity(
          chargeNumber = "1",
          punishmentId = 1,
          completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(
            completed = false,
            outcome = NotCompletedOutcome.PARTIAL_ACTIVATE,
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("PARTIAL_ACTIVATE requires daysToActivate")
    }

    @Test
    fun `throws exception if suspended extension missing date`() {
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.CONFINEMENT,
        rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
        schedule = mutableListOf(PunishmentSchedule(suspendedUntil = LocalDate.now(), duration = 10)),
      )

      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication(chargeNumber = "2").also {
          it.addPunishment(punishment)
        },
      )

      assertThatThrownBy {
        punishmentsService.completeRehabilitativeActivity(
          chargeNumber = "1",
          punishmentId = 1,
          completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(
            completed = false,
            outcome = NotCompletedOutcome.EXT_SUSPEND,
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("EXT_SUSPEND requires a suspendedUntil")
    }

    @Test
    fun `cannot extend suspension when additional days is a live consecutive target`() {
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.ADDITIONAL_DAYS,
        rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
        schedule = mutableListOf(PunishmentSchedule(id = 1, duration = 10)),
      )
      val report = activeAdditionalDaysReport("1", PunishmentType.ADDITIONAL_DAYS).also {
        it.clearPunishments()
        it.addPunishment(punishment)
      }
      whenever(reportedAdjudicationRepository.findByChargeNumber("1")).thenReturn(report)
      whenever(
        reportedAdjudicationRepository.findChargeProvedReportsWithActiveConsecutivePunishments(
          "1",
          listOf(PunishmentType.ADDITIONAL_DAYS.name),
        ),
      ).thenReturn(listOf(activeAdditionalDaysReport("2", PunishmentType.ADDITIONAL_DAYS, consecutiveTo = "1")))

      assertThatThrownBy {
        punishmentsService.completeRehabilitativeActivity(
          chargeNumber = "1",
          punishmentId = 1,
          completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(
            completed = false,
            outcome = NotCompletedOutcome.EXT_SUSPEND,
            suspendedUntil = LocalDate.now().plusDays(10),
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessage("Unable to modify: ADDITIONAL_DAYS is linked to another report")

      assertThat(punishment.getSchedule()).hasSize(1)
      inOrder(reportedAdjudicationRepository) {
        verify(reportedAdjudicationRepository).lockConsecutivePunishmentOperationsForPrisoner(report.prisonerNumber)
        verify(reportedAdjudicationRepository).findByChargeNumberForUpdate("1")
        verify(reportedAdjudicationRepository).findChargeProvedReportsWithActiveConsecutivePunishments(
          "1",
          listOf(PunishmentType.ADDITIONAL_DAYS.name),
        )
      }
    }

    @Test
    fun `completed = yes`() {
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.CONFINEMENT,
        suspendedUntil = LocalDate.now(),
        rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
        schedule = mutableListOf(PunishmentSchedule(suspendedUntil = LocalDate.now(), duration = 10)),
      )

      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication()
          .also {
            it.clearPunishments()
            it.addPunishment(punishment)
          },
      )

      punishmentsService.completeRehabilitativeActivity(
        chargeNumber = "1",
        punishmentId = 1,
        completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(completed = true),
      )

      assertThat(punishment.rehabCompleted).isTrue()
    }

    @Test
    fun `completed = no - full activation`() {
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.CONFINEMENT,
        suspendedUntil = LocalDate.now(),
        rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
        schedule = mutableListOf(PunishmentSchedule(id = 1, suspendedUntil = LocalDate.now(), duration = 10)),
      )

      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication()
          .also {
            it.clearPunishments()
            it.addPunishment(punishment)
          },
      )

      punishmentsService.completeRehabilitativeActivity(
        chargeNumber = "1",
        punishmentId = 1,
        completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(
          completed = false,
          outcome = NotCompletedOutcome.FULL_ACTIVATE,
        ),
      )

      assertThat(punishment.rehabCompleted).isFalse()
      assertThat(punishment.rehabNotCompletedOutcome).isEqualTo(NotCompletedOutcome.FULL_ACTIVATE)
      assertThat(punishment.getSuspendedUntil()).isNull()
      assertThat(punishment.getSchedule().size).isEqualTo(2)
      assertThat(punishment.getSchedule().first { it.id == null }.suspendedUntil).isNull()
      assertThat(punishment.getSchedule().first { it.id == null }.startDate).isEqualTo(LocalDate.now())
      assertThat(punishment.getSchedule().first { it.id == null }.endDate).isEqualTo(LocalDate.now().plusDays(10))
    }

    @Test
    fun `completed = no - partial activation`() {
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.CONFINEMENT,
        suspendedUntil = LocalDate.now(),
        rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
        schedule = mutableListOf(PunishmentSchedule(id = 1, suspendedUntil = LocalDate.now(), duration = 10)),
      )

      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication()
          .also {
            it.clearPunishments()
            it.addPunishment(punishment)
          },
      )

      punishmentsService.completeRehabilitativeActivity(
        chargeNumber = "1",
        punishmentId = 1,
        completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(
          completed = false,
          outcome = NotCompletedOutcome.PARTIAL_ACTIVATE,
          daysToActivate = 5,
        ),
      )

      assertThat(punishment.rehabCompleted).isFalse()
      assertThat(punishment.rehabNotCompletedOutcome).isEqualTo(NotCompletedOutcome.PARTIAL_ACTIVATE)
      assertThat(punishment.getSuspendedUntil()).isNull()
      assertThat(punishment.getSchedule().size).isEqualTo(2)
      assertThat(punishment.getSchedule().first { it.id == null }.duration).isEqualTo(5)
      assertThat(punishment.getSchedule().first { it.id == null }.startDate).isEqualTo(LocalDate.now())
      assertThat(punishment.getSchedule().first { it.id == null }.endDate).isEqualTo(LocalDate.now().plusDays(5))
    }

    @Test
    fun `partially activating a rehabilitative visits punishment emits its updated schedule`() {
      val today = LocalDate.now()
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.RESTRICTION_OF_SOCIAL_VISITS,
        hasChildUnder18 = true,
        suspendedUntil = today.plusDays(30),
        rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
        schedule = mutableListOf(
          PunishmentSchedule(id = 1, suspendedUntil = today.plusDays(30), duration = 28).also {
            it.createDateTime = LocalDateTime.now()
          },
        ),
      )
      val report = entityBuilder.reportedAdjudication(chargeNumber = "1").also {
        it.clearPunishments()
        it.addPunishment(punishment)
      }
      whenever(reportedAdjudicationRepository.findByChargeNumber("1")).thenReturn(report)
      whenever(reportedAdjudicationRepository.save(report)).thenReturn(report)

      val response = punishmentsService.completeRehabilitativeActivity(
        chargeNumber = "1",
        punishmentId = 1,
        completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(
          completed = false,
          outcome = NotCompletedOutcome.PARTIAL_ACTIVATE,
          daysToActivate = 5,
        ),
      )

      assertThat(response.lossOfVisitsChangeType).isEqualTo(LossOfVisitsChangeType.UPDATED)
      response.toLossOfVisitsEvent(LossOfVisitsChangeType.UPDATED).details.visitsPunishments.single().also {
        assertThat(it.duration).isEqualTo(5)
        assertThat(it.startDate).isEqualTo(today)
        assertThat(it.endDate).isEqualTo(today.plusDays(4))
        assertThat(it.suspendedUntil).isNull()
      }
    }

    @CsvSource("0", "29")
    @ParameterizedTest
    fun `rejects partial activation outside the visits punishment duration`(daysToActivate: Int) {
      val today = LocalDate.now()
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.RESTRICTION_OF_SOCIAL_VISITS,
        hasChildUnder18 = true,
        suspendedUntil = today.plusDays(30),
        rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
        schedule = mutableListOf(
          PunishmentSchedule(id = 1, suspendedUntil = today.plusDays(30), duration = 28).also {
            it.createDateTime = LocalDateTime.now()
          },
        ),
      )
      val report = entityBuilder.reportedAdjudication(chargeNumber = "1").also {
        it.clearPunishments()
        it.addPunishment(punishment)
      }
      whenever(reportedAdjudicationRepository.findByChargeNumber("1")).thenReturn(report)

      assertThatThrownBy {
        punishmentsService.completeRehabilitativeActivity(
          chargeNumber = "1",
          punishmentId = 1,
          completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(
            completed = false,
            outcome = NotCompletedOutcome.PARTIAL_ACTIVATE,
            daysToActivate = daysToActivate,
          ),
        )
      }.isInstanceOf(ValidationException::class.java)
        .hasMessageContaining("daysToActivate for RESTRICTION_OF_SOCIAL_VISITS must be between 1 and 28 days")

      assertThat(punishment.getSchedule()).hasSize(1)
    }

    @Test
    fun `completed = no - suspended extension`() {
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.CONFINEMENT,
        rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
        suspendedUntil = LocalDate.now(),
        schedule = mutableListOf(PunishmentSchedule(id = 1, suspendedUntil = LocalDate.now(), duration = 10)),
      )

      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication()
          .also {
            it.clearPunishments()
            it.addPunishment(punishment)
          },
      )

      punishmentsService.completeRehabilitativeActivity(
        chargeNumber = "1",
        punishmentId = 1,
        completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(
          completed = false,
          outcome = NotCompletedOutcome.EXT_SUSPEND,
          suspendedUntil = LocalDate.now().plusDays(10),
        ),
      )

      assertThat(punishment.rehabCompleted).isFalse()
      assertThat(punishment.rehabNotCompletedOutcome).isEqualTo(NotCompletedOutcome.EXT_SUSPEND)
      assertThat(punishment.getSuspendedUntil()).isEqualTo(LocalDate.now().plusDays(10))
      assertThat(punishment.getSchedule().size).isEqualTo(2)
      assertThat(punishment.getSchedule().first { it.id == null }.duration).isEqualTo(10)
      assertThat(punishment.getSchedule().first { it.id == null }.suspendedUntil).isEqualTo(
        LocalDate.now().plusDays(10),
      )
    }

    @Test
    fun `completed = no - no action`() {
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.CONFINEMENT,
        suspendedUntil = LocalDate.now(),
        rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
        schedule = mutableListOf(PunishmentSchedule(id = 1, suspendedUntil = LocalDate.now(), duration = 10)),
      )

      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication()
          .also {
            it.clearPunishments()
            it.addPunishment(punishment)
          },
      )

      punishmentsService.completeRehabilitativeActivity(
        chargeNumber = "1",
        punishmentId = 1,
        completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(
          completed = false,
          outcome = NotCompletedOutcome.NO_ACTION,
        ),
      )

      assertThat(punishment.rehabCompleted).isFalse()
      assertThat(punishment.rehabNotCompletedOutcome).isEqualTo(NotCompletedOutcome.NO_ACTION)
      assertThat(punishment.getSuspendedUntil()).isEqualTo(LocalDate.now())
      assertThat(punishment.getSchedule().size).isEqualTo(1)
    }

    @CsvSource(
      "FULL_ACTIVATE, NO_ACTION",
      "PARTIAL_ACTIVATE, NO_ACTION",
      "EXT_SUSPEND, NO_ACTION",
      "FULL_ACTIVATE,",
      "PARTIAL_ACTIVATE,",
      "EXT_SUSPEND,",
    )
    @ParameterizedTest
    fun `SPIKE calling endpoint twice, case to handle is switch to no action, remove latest schedule`(
      notCompletedOutcome: NotCompletedOutcome,
      newOutcome: NotCompletedOutcome?,
    ) {
      val punishment = Punishment(
        id = 1,
        type = PunishmentType.CONFINEMENT,
        suspendedUntil = LocalDate.now(),
        rehabilitativeActivities = mutableListOf(RehabilitativeActivity()),
        rehabCompleted = newOutcome == null,
        rehabNotCompletedOutcome = notCompletedOutcome,
        schedule = mutableListOf(
          PunishmentSchedule(id = 1, suspendedUntil = LocalDate.now(), duration = 10).also {
            it.createDateTime = LocalDateTime.now()
          },
          PunishmentSchedule(id = 2, startDate = LocalDate.now(), endDate = LocalDate.now(), duration = 10).also {
            it.createDateTime = LocalDateTime.now().plusDays(1)
          },
        ),
      )

      whenever(reportedAdjudicationRepository.findByChargeNumber(any())).thenReturn(
        entityBuilder.reportedAdjudication()
          .also {
            it.clearPunishments()
            it.addPunishment(punishment)
          },
      )

      punishmentsService.completeRehabilitativeActivity(
        chargeNumber = "1",
        punishmentId = 1,
        completeRehabilitativeActivityRequest = CompleteRehabilitativeActivityRequest(
          completed = false,
          outcome = NotCompletedOutcome.NO_ACTION,
        ),
      )

      assertThat(punishment.rehabCompleted).isFalse()
      assertThat(punishment.rehabNotCompletedOutcome).isEqualTo(NotCompletedOutcome.NO_ACTION)
      assertThat(punishment.getSuspendedUntil()).isEqualTo(LocalDate.now())
      assertThat(punishment.getSchedule().size).isEqualTo(1)
    }
  }

  companion object {

    fun activeAdditionalDaysReport(
      chargeNumber: String,
      type: PunishmentType,
      consecutiveTo: String? = null,
    ): ReportedAdjudication = entityBuilder.reportedAdjudication(
      chargeNumber = chargeNumber,
      dateTime = DATE_TIME_OF_INCIDENT,
    ).also { report ->
      report.status = ReportedAdjudicationStatus.CHARGE_PROVED
      report.hearings.first().oicHearingType = OicHearingType.INAD_ADULT
      report.addOutcome(Outcome(code = OutcomeCode.CHARGE_PROVED))
      report.addPunishment(
        Punishment(
          type = type,
          consecutiveToChargeNumber = consecutiveTo,
          schedule = mutableListOf(PunishmentSchedule(duration = 1)),
        ),
      )
    }

    fun socialVisitsPunishment(
      duration: Int,
      startDate: LocalDate,
      endDate: LocalDate,
    ) = Punishment(
      id = 1,
      type = PunishmentType.RESTRICTION_OF_SOCIAL_VISITS,
      hasChildUnder18 = true,
      schedule = mutableListOf(
        PunishmentSchedule(id = 1, duration = duration, startDate = startDate, endDate = endDate).also {
          it.createDateTime = LocalDateTime.now()
        },
      ),
    )

    fun getRequest(
      id: Long? = null,
      type: PunishmentType,
      startDate: LocalDate? = null,
      endDate: LocalDate? = null,
    ): PunishmentRequest = when (type) {
      PunishmentType.PRIVILEGE -> PunishmentRequest(
        id = id,
        type = type,
        privilegeType = PrivilegeType.ASSOCIATION,
        duration = 1,
        startDate = startDate,
        endDate = endDate,
      )

      PunishmentType.EARNINGS -> PunishmentRequest(
        id = id,
        type = type,
        stoppagePercentage = 10,
        duration = 1,
        startDate = startDate,
        endDate = endDate,
      )

      else -> PunishmentRequest(id = id, type = type, duration = 1, startDate = startDate, endDate = endDate)
    }
  }
}
