package uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.repositories

import jakarta.persistence.LockModeType
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.CrudRepository
import org.springframework.data.repository.query.Param
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.PunishmentType
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.ReportedAdjudication
import uk.gov.justice.digital.hmpps.hmppsmanageadjudicationsapi.entities.ReportedAdjudicationStatus
import java.time.LocalDate
import java.time.LocalDateTime

interface ReportedAdjudicationRepository : CrudRepository<ReportedAdjudication, Long> {

  fun findByCreatedByUserIdAndOriginatingAgencyIdAndDateTimeOfDiscoveryBetweenAndStatusIn(
    userId: String,
    agencyId: String,
    startDate: LocalDateTime,
    endDate: LocalDateTime,
    statuses: List<ReportedAdjudicationStatus>,
    pageable: Pageable,
  ): Page<ReportedAdjudication>

  @Query(
    value = "select * from reported_adjudications ra $TRANSFER_IN_REPORTS_WHERE_CLAUSE",
    nativeQuery = true,
  )
  fun findTransfersInByAgency(
    @Param("agencyId") agencyId: String,
    @Param("statuses") statuses: List<String>,
    pageable: Pageable,
  ): Page<ReportedAdjudication>

  @Query(
    value = "select * from reported_adjudications ra $TRANSFER_OUT_REPORTS_WHERE_CLAUSE",
    nativeQuery = true,
  )
  fun findTransfersOutByAgency(
    @Param("agencyId") agencyId: String,
    @Param("statuses") statuses: List<String>,
    @Param("cutOffDate") cutOffDate: LocalDateTime,
    pageable: Pageable,
  ): Page<ReportedAdjudication>

  @Query(
    value = "select * from reported_adjudications ra $TRANSFER_ALL_REPORTS_WHERE_CLAUSE",
    nativeQuery = true,
  )
  fun findTransfersAllByAgency(
    @Param("agencyId") agencyId: String,
    @Param("statuses") statuses: List<String>,
    @Param("cutOffDate") cutOffDate: LocalDateTime,
    pageable: Pageable,
  ): Page<ReportedAdjudication>

  @Query(
    value = "select * from reported_adjudications ra $ALL_REPORTS_WHERE_CLAUSE",
    nativeQuery = true,
  )
  fun findAllReportsByAgency(
    @Param("agencyId") agencyId: String,
    @Param("startDate") startDate: LocalDateTime,
    @Param("endDate") endDate: LocalDateTime,
    @Param("statuses") statuses: List<String>,
    pageable: Pageable,
  ): Page<ReportedAdjudication>

  @Query(
    value = """
      select * from reported_adjudications ra 
      where ra.status in :statuses and ra.date_time_of_discovery > :startDate and ra.date_time_of_discovery <= :endDate 
      and (ra.originating_agency_id = :agencyId or ra.override_agency_id = :agencyId) order by ra.date_time_of_discovery asc
      """,
    nativeQuery = true,
  )
  fun findReportsForIssue(
    @Param("agencyId") agencyId: String,
    @Param("startDate") startDate: LocalDateTime,
    @Param("endDate") endDate: LocalDateTime,
    @Param("statuses") statuses: List<String>,
  ): List<ReportedAdjudication>

  @Query(
    value = """
      select * from reported_adjudications ra 
      where ra.date_time_of_first_hearing > :startDate and ra.date_time_of_first_hearing <= :endDate 
      and ra.status in :statuses 
      and (ra.originating_agency_id = :agencyId or ra.override_agency_id = :agencyId) order by ra.date_time_of_first_hearing asc
      """,
    nativeQuery = true,
  )
  fun findReportsForPrint(
    @Param("agencyId") agencyId: String,
    @Param("startDate") startDate: LocalDateTime,
    @Param("endDate") endDate: LocalDateTime,
    @Param("statuses") statuses: List<String>,
  ): List<ReportedAdjudication>

  fun findByChargeNumber(chargeNumber: String): ReportedAdjudication?

  @Query("SELECT ra.prisonerNumber FROM ReportedAdjudication ra WHERE ra.chargeNumber = :chargeNumber")
  fun findPrisonerNumberByChargeNumber(
    @Param("chargeNumber") chargeNumber: String,
  ): String?

  /**
   * A stable per-prisoner mutex for consecutive-punishment writes. Every such write takes this
   * lock before locking an individual charge, preventing opposite chain edits from acquiring
   * charge locks in opposite orders.
   */
  @Query(
    value = """
      SELECT id
      FROM reported_adjudications
      WHERE prisoner_number = :prisonerNumber
      ORDER BY id
      LIMIT 1
      FOR UPDATE
    """,
    nativeQuery = true,
  )
  fun lockConsecutivePunishmentOperationsForPrisoner(
    @Param("prisonerNumber") prisonerNumber: String,
  ): Long?

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT ra FROM ReportedAdjudication ra WHERE ra.chargeNumber = :chargeNumber")
  fun findByChargeNumberForUpdate(
    @Param("chargeNumber") chargeNumber: String,
  ): ReportedAdjudication?

  fun findByChargeNumberIn(chargeNumbers: List<String>): List<ReportedAdjudication>

  fun findByStatusAndPrisonerNumberAndPunishmentsSuspendedUntilAfter(
    status: ReportedAdjudicationStatus,
    prisonerNumber: String,
    date: LocalDate,
  ): List<ReportedAdjudication>

  fun findByPrisonerNumberAndStatusInAndPunishmentsSuspendedUntilAfter(
    prisonerNumber: String,
    statuses: List<ReportedAdjudicationStatus>,
    date: LocalDate,
  ): List<ReportedAdjudication>

  fun findByStatusAndPrisonerNumberAndPunishmentsTypeAndPunishmentsSuspendedUntilIsNull(
    status: ReportedAdjudicationStatus,
    prisonerNumber: String,
    punishmentType: PunishmentType,
  ): List<ReportedAdjudication>

  fun findByPrisonerNumberAndStatusIn(
    prisonerNumber: String,
    statuses: List<ReportedAdjudicationStatus>,
  ): List<ReportedAdjudication>

  fun countByOriginatingAgencyIdAndStatus(agencyId: String, status: ReportedAdjudicationStatus): Long

  fun countByOverrideAgencyIdAndStatusInAndDateTimeOfDiscoveryAfter(
    agencyId: String,
    statuses: List<ReportedAdjudicationStatus>,
    cutOffDate: LocalDateTime,
  ): Long

  fun countByOriginatingAgencyIdAndOverrideAgencyIdIsNullAndStatusInAndDateTimeOfDiscoveryAfter(
    agencyId: String,
    statuses: List<ReportedAdjudicationStatus>,
    cutOffDate: LocalDateTime,
  ): Long

  fun findByPunishmentsActivatedByChargeNumber(chargeNumber: String): List<ReportedAdjudication>

  @Query(
    value = "select charge_number from reported_adjudications ra where ra.status in :statuses",
    nativeQuery = true,
  )
  fun findChargeNumbersByStatus(
    @Param("statuses") statuses: List<String>,
  ): List<String>

  @Query(
    value = "select count(1) from reported_adjudications ra where ra.status in :statuses $TRANSFER_IN",
    nativeQuery = true,
  )
  fun countTransfersIn(
    @Param("agencyId") agencyId: String,
    @Param("statuses") statuses: List<String>,
  ): Long

  @Query(
    value = "select count(1) from reported_adjudications ra where ra.status in :statuses $TRANSFER_OUT",
    nativeQuery = true,
  )
  fun countTransfersOut(
    @Param("agencyId") agencyId: String,
    @Param("statuses") statuses: List<String>,
    @Param("cutOffDate") cutOffDate: LocalDateTime,
  ): Long

  @Query(
    value = "$REPORTS_WITH_ACTIVE_CONSECUTIVE_PUNISHMENTS_QUERY $LATEST_OUTCOME_IS_CHARGE_PROVED",
    nativeQuery = true,
  )
  fun findChargeProvedReportsWithActiveConsecutivePunishments(
    @Param("chargeNumber") chargeNumber: String,
    @Param("types") types: List<String>,
  ): List<ReportedAdjudication>

  @Query(
    value = "$LOOPED_CONSECUTIVE_PUNISHMENTS_QUERY SELECT DISTINCT prisoner_number FROM looped_charges ORDER BY prisoner_number",
    nativeQuery = true,
  )
  fun findPrisonerNumbersWithLoopedConsecutivePunishments(): List<String>

  @Query(
    value = "$LOOPED_CONSECUTIVE_PUNISHMENTS_QUERY SELECT punishment_id_to_clear FROM looped_charges WHERE prisoner_number = :prisonerNumber",
    nativeQuery = true,
  )
  fun findLoopedConsecutivePunishmentIdsToClearForPrisoner(
    @Param("prisonerNumber") prisonerNumber: String,
  ): List<Long>

  @Query(
    value = """
      SELECT DISTINCT ra.prisoner_number
      FROM reported_adjudications ra
      JOIN punishment p ON p.reported_adjudication_fk_id = ra.id
      WHERE p.consecutive_to_charge_number IS NOT NULL
        AND p.type::text IN (:types)
        AND p.suspended_until IS NULL
        AND COALESCE(p.deleted, false) = false
      ORDER BY ra.prisoner_number
    """,
    nativeQuery = true,
  )
  fun findPrisonerNumbersWithActiveConsecutivePunishments(
    @Param("types") types: List<String>,
  ): List<String>

  @Query(value = "SELECT nextval(:sequenceName)", nativeQuery = true)
  fun getNextChargeSequence(
    @Param("sequenceName") sequenceName: String,
  ): Long

  @Query(
    value = """
    SELECT COUNT(1) 
    FROM (SELECT DISTINCT ra.charge_number FROM reported_adjudications ra
    JOIN hearing h ON h.reported_adjudication_fk_id = ra.id
    JOIN hearing_outcome ho ON ho.id = h.outcome_id
    WHERE
     ra.status = 'CHARGE_PROVED' 
     AND ra.offender_booking_id = :bookingId
     AND h.date_time_of_hearing >= :cutOff 
     AND ho.code = 'COMPLETE') tbl
  """,
    nativeQuery = true,
  )
  fun activeChargeProvedForBookingId(
    @Param("bookingId") bookingId: Long,
    @Param("cutOff") cutOff: LocalDateTime,
  ): Long

  @Query(
    value = "select * from reported_adjudications ra $BOOKING_ID_REPORTS_WITH_DATE_WHERE_CLAUSE",
    nativeQuery = true,
  )
  fun findAdjudicationsForBooking(
    @Param("offenderBookingId") offenderBookingId: Long,
    @Param("agencies") agencies: List<String>,
    @Param("startDate") startDate: LocalDateTime,
    @Param("endDate") endDate: LocalDateTime,
    @Param("statuses") statuses: List<String>,
    pageable: Pageable,
  ): Page<ReportedAdjudication>

  @Query(
    value = "select distinct ra.* from reported_adjudications ra $BOOKING_ID_AND_PUNISHMENTS_REPORTS_WITH_DATE_WHERE_CLAUSE",
    nativeQuery = true,
  )
  fun findAdjudicationsForBookingWithPunishments(
    @Param("offenderBookingId") offenderBookingId: Long,
    @Param("agencies") agencies: List<String>,
    @Param("startDate") startDate: LocalDateTime,
    @Param("endDate") endDate: LocalDateTime,
    @Param("statuses") statuses: List<String>,
    @Param("ada") ada: Boolean,
    @Param("pada") pada: Boolean,
    @Param("suspended") suspended: Boolean,
    pageable: Pageable,
  ): Page<ReportedAdjudication>

  @Query(
    value = "select * from reported_adjudications ra $PRISONER_REPORTS_WITH_DATE_WHERE_CLAUSE",
    nativeQuery = true,
  )
  fun findAdjudicationsForPrisoner(
    @Param("prisonerNumber") prisonerNumber: String,
    @Param("startDate") startDate: LocalDateTime,
    @Param("endDate") endDate: LocalDateTime,
    @Param("statuses") statuses: List<String>,
    pageable: Pageable,
  ): Page<ReportedAdjudication>

  @Query(
    value = "select distinct ra.* from reported_adjudications ra $PRISONER_REPORTS_AND_PUNISHMENTS_WITH_DATE_WHERE_CLAUSE",
    nativeQuery = true,
  )
  fun findAdjudicationsForPrisonerWithPunishments(
    @Param("prisonerNumber") prisonerNumber: String,
    @Param("startDate") startDate: LocalDateTime,
    @Param("endDate") endDate: LocalDateTime,
    @Param("statuses") statuses: List<String>,
    @Param("ada") ada: Boolean,
    @Param("pada") pada: Boolean,
    @Param("suspended") suspended: Boolean,
    pageable: Pageable,
  ): Page<ReportedAdjudication>

  @Query(
    value = "select * from reported_adjudications ra $PRISONER_AT_AGENCIES_REPORTS_WITH_DATE_WHERE_CLAUSE",
    nativeQuery = true,
  )
  fun findAdjudicationsForPrisonerAtAgencies(
    @Param("prisonerNumber") prisonerNumber: String,
    @Param("agencies") agencies: List<String>,
    @Param("startDate") startDate: LocalDateTime,
    @Param("endDate") endDate: LocalDateTime,
    @Param("statuses") statuses: List<String>,
    pageable: Pageable,
  ): Page<ReportedAdjudication>

  @Query(
    value = "select distinct ra.* from reported_adjudications ra $PRISONER_AT_AGENCIES_REPORTS_AND_PUNISHMENTS_WITH_DATE_WHERE_CLAUSE",
    nativeQuery = true,
  )
  fun findAdjudicationsForPrisonerAtAgenciesWithPunishments(
    @Param("prisonerNumber") prisonerNumber: String,
    @Param("agencies") agencies: List<String>,
    @Param("startDate") startDate: LocalDateTime,
    @Param("endDate") endDate: LocalDateTime,
    @Param("statuses") statuses: List<String>,
    @Param("ada") ada: Boolean,
    @Param("pada") pada: Boolean,
    @Param("suspended") suspended: Boolean,
    pageable: Pageable,
  ): Page<ReportedAdjudication>

  fun findByPrisonerNumber(prisonerNumber: String): List<ReportedAdjudication>

  fun findByPrisonerNumberAndDateTimeOfDiscoveryBetween(
    prisonerNumber: String,
    fromDate: LocalDateTime,
    toDate: LocalDateTime,
  ): List<ReportedAdjudication>

  fun findByIncidentRoleAssociatedPrisonersNumber(prisonerNumber: String): List<ReportedAdjudication>

  fun findByOffenceDetailsVictimPrisonersNumber(prisonerNumber: String): List<ReportedAdjudication>

  fun findByOffenderBookingId(offenderBookingId: Long): List<ReportedAdjudication>

  fun findByOffenderBookingIdAndStatus(
    offenderBookingId: Long,
    status: ReportedAdjudicationStatus,
  ): List<ReportedAdjudication>

  fun findByStatusAndOffenderBookingIdAndPunishmentsSuspendedUntilIsNullAndPunishmentsScheduleEndDateIsAfter(
    status: ReportedAdjudicationStatus,
    offenderBookingId: Long,
    cutOff: LocalDate,
  ): List<ReportedAdjudication>

  fun findByPrisonerNumberAndChargeNumberStartsWith(
    prisonerNumber: String,
    chargeNumber: String,
  ): List<ReportedAdjudication>

  fun existsByOffenderBookingId(offenderBookingId: Long): Boolean

  companion object {

    private const val REPORTS_WITH_ACTIVE_CONSECUTIVE_PUNISHMENTS_QUERY = """
      SELECT DISTINCT ra.*
      FROM reported_adjudications ra
      JOIN punishment p ON p.reported_adjudication_fk_id = ra.id
      JOIN reported_adjudications ra2 ON ra2.charge_number = p.consecutive_to_charge_number
      WHERE p.consecutive_to_charge_number = :chargeNumber
        AND p.type::text IN (:types)
        AND p.suspended_until IS NULL
        AND COALESCE(p.deleted, false) = false
    """

    private const val LOOPED_CONSECUTIVE_PUNISHMENTS_QUERY = """
      WITH looped_charges AS (
        SELECT DISTINCT
          CASE
            WHEN ra1.create_datetime < ra2.create_datetime THEN p1.id
            WHEN ra2.create_datetime < ra1.create_datetime THEN p2.id
            ELSE least(p1.id, p2.id)
          END AS punishment_id_to_clear,
          ra1.prisoner_number
        FROM reported_adjudications ra1
        JOIN punishment p1 ON p1.reported_adjudication_fk_id = ra1.id AND coalesce(p1.deleted, false) = false
        JOIN reported_adjudications ra2 ON ra2.charge_number = p1.consecutive_to_charge_number
                                       AND ra2.prisoner_number = ra1.prisoner_number
        JOIN punishment p2 ON p2.reported_adjudication_fk_id = ra2.id AND coalesce(p2.deleted, false) = false
        WHERE p2.consecutive_to_charge_number = ra1.charge_number
          AND p2.type = p1.type
          AND ra1.id < ra2.id
      )
    """

    private const val LATEST_OUTCOME_IS_CHARGE_PROVED = """
      AND (
        SELECT o.code
        FROM outcome o
        WHERE o.reported_adjudication_fk_id = ra.id
          AND COALESCE(o.deleted, false) = false
        ORDER BY COALESCE(o.actual_created_date, o.create_datetime) DESC, o.id DESC
        LIMIT 1
      ) = 'CHARGE_PROVED'
    """

    private const val STATUS_FILTER = "ra.status in :statuses "
    private const val DATE_AND_STATUS_FILTER =
      "ra.date_time_of_discovery > :startDate and ra.date_time_of_discovery <= :endDate and $STATUS_FILTER"

    /** Includes a report at exactly the start date, and leaves out one at exactly the end date */
    private const val FROM_START_UNTIL_END_AND_STATUS_FILTER =
      "ra.date_time_of_discovery >= :startDate and ra.date_time_of_discovery < :endDate and $STATUS_FILTER"
    private const val AGENCY_AND_TRANSFER_STATUS_FILTER =
      "and ((ra.originating_agency_id = :agencyId and (ra.override_agency_id is null or ra.status = 'AWAITING_REVIEW')) or ra.override_agency_id = :agencyId)"
    private const val AGENCIES_INC_TRANSFERS_FILTER =
      "and (ra.originating_agency_id in :agencies or ra.override_agency_id in :agencies)"
    private const val TRANSFER_OUT = """
      and ra.override_agency_id is not null 
      and ra.originating_agency_id = :agencyId 
      and ra.date_time_of_discovery >= :cutOffDate 
      and (
      ra.status = 'AWAITING_REVIEW' 
       or (
        ra.status = 'SCHEDULED' 
        and 
        0 = (select count(1) from hearing h where h.agency_id = ra.override_agency_id and h.charge_number = ra.charge_number)
        )
       )
       """

    private const val TRANSFER_IN =
      "and ra.override_agency_id = :agencyId and coalesce(ra.last_modified_agency_id,ra.originating_agency_id) != :agencyId"

    private const val PUNISHMENTS_FILTER = """
      (
       (:ada is true and p.type = 'ADDITIONAL_DAYS') 
       or 
       (:suspended is true and p.suspended_until is not null and p.activated_by_charge_number is null) 
       or 
       (:pada is true and p.type = 'PROSPECTIVE_DAYS')
       )
       and (p.deleted <> true OR p.deleted IS NULL)
    """

    const val BOOKING_ID_REPORTS_WITH_DATE_WHERE_CLAUSE =
      "where ra.offender_booking_id = :offenderBookingId and $DATE_AND_STATUS_FILTER $AGENCIES_INC_TRANSFERS_FILTER"

    const val BOOKING_ID_AND_PUNISHMENTS_REPORTS_WITH_DATE_WHERE_CLAUSE = """
      join punishment p on p.reported_adjudication_fk_id = ra.id 
      where ra.offender_booking_id = :offenderBookingId 
      and $PUNISHMENTS_FILTER and $DATE_AND_STATUS_FILTER $AGENCIES_INC_TRANSFERS_FILTER
      """

    const val PRISONER_REPORTS_WITH_DATE_WHERE_CLAUSE =
      "where ra.prisoner_number = :prisonerNumber and $FROM_START_UNTIL_END_AND_STATUS_FILTER"

    const val PRISONER_REPORTS_AND_PUNISHMENTS_WITH_DATE_WHERE_CLAUSE = """
      join punishment p on p.reported_adjudication_fk_id = ra.id 
      where ra.prisoner_number = :prisonerNumber 
      and $PUNISHMENTS_FILTER and $FROM_START_UNTIL_END_AND_STATUS_FILTER
      """

    const val PRISONER_AT_AGENCIES_REPORTS_WITH_DATE_WHERE_CLAUSE =
      "$PRISONER_REPORTS_WITH_DATE_WHERE_CLAUSE $AGENCIES_INC_TRANSFERS_FILTER"

    const val PRISONER_AT_AGENCIES_REPORTS_AND_PUNISHMENTS_WITH_DATE_WHERE_CLAUSE =
      "$PRISONER_REPORTS_AND_PUNISHMENTS_WITH_DATE_WHERE_CLAUSE $AGENCIES_INC_TRANSFERS_FILTER"

    const val ALL_REPORTS_WHERE_CLAUSE = "where $DATE_AND_STATUS_FILTER $AGENCY_AND_TRANSFER_STATUS_FILTER"

    const val TRANSFER_IN_REPORTS_WHERE_CLAUSE = "where $STATUS_FILTER $TRANSFER_IN"

    const val TRANSFER_OUT_REPORTS_WHERE_CLAUSE = "where $STATUS_FILTER $TRANSFER_OUT"

    const val TRANSFER_ALL_REPORTS_WHERE_CLAUSE = """
      where $STATUS_FILTER
      and (
        (ra.status in ('AWAITING_REVIEW','SCHEDULED') $TRANSFER_OUT)
      or 
        ( ra.status in ('REFER_POLICE', 'REFER_INAD','UNSCHEDULED', 'ADJOURNED') $TRANSFER_IN)
      )
       """
  }
}
