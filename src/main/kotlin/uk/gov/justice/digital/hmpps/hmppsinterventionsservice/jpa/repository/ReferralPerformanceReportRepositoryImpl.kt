package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.repository

import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import jakarta.persistence.Query
import mu.KLogging
import net.logstash.logback.argument.StructuredArguments.kv
import org.springframework.stereotype.Repository
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.reporting.serviceprovider.performance.PerformanceReportSqlTimings
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.reporting.serviceprovider.performance.model.ReferralPerformanceReport
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.reporting.serviceprovider.performance.toPerformanceReportString
import java.math.BigDecimal
import java.sql.Date
import java.sql.Timestamp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.*
import kotlin.collections.ArrayList
import kotlin.time.TimeSource

@Repository
class ReferralPerformanceReportRepositoryImpl(
  private val sqlTimings: PerformanceReportSqlTimings,
) : ReferralPerformanceReportRepository {
  companion object : KLogging()

  @PersistenceContext
  private lateinit var entityManager: EntityManager

  private fun reportQuery(): String = "select distinct * from performance_report(string_to_array(cast(:contractReferences as text), ' '), cast(:sent_from as timestamp), cast(:sent_to as timestamp))" // now filtering for unique rows

  private fun eosrScoreQuery(): String = "select * from performance_report_eosr_outcome_score(:eosrId)"

  private fun attendedAppointmentCountQuery(): String = "select * from performance_report_attendances_count(:referralId)"

  private fun firstAttendanceDateQuery(): String = "select * from performance_report_first_attendance(:referralId)"

  override fun serviceProviderReportReferrals(
    from: OffsetDateTime,
    to: OffsetDateTime,
    contractReferences: String,
  ): List<ReferralPerformanceReport> {
    val query = entityManager.createNativeQuery(reportQuery())
    query.setParameter("contractReferences", contractReferences)
    query.setParameter("sent_from", Timestamp.valueOf(from.atZoneSameInstant(ZoneOffset.UTC).toLocalDateTime()))
    query.setParameter("sent_to", Timestamp.valueOf(to.atZoneSameInstant(ZoneOffset.UTC).toLocalDateTime()))
    val result = timedResultList(query, "performance_report", logImmediately = true)
    val records: MutableList<ReferralPerformanceReport> = mutableListOf()
    result.forEach { row ->
      check(row is Array<*>) { "Expected performance_report to return an array of columns" }

      val referralId = row[0] as UUID
      val referralReference = row[1] as String
      val contractReference = row[2] as String
      val organisationId = row[3] as String
      val currentAssigneeEmail = row[4] as String?
      val crn = row[5] as String
      val dateReferralReceived = timestampToOffset(row[6]) ?: OffsetDateTime.now(ZoneOffset.UTC)
      val dateSupplierAssessmentFirstArranged = timestampToOffset(row[7])
      val dateSupplierAssessmentFirstScheduledFor = timestampToOffset(row[8])
      val dateSupplierAssessmentFirstNotAttended = timestampToOffset(row[9])
      val dateSupplierAssessmentFirstAttended = timestampToOffset(row[10])
      val dateSupplierAssessmentFirstCompleted = timestampToOffset(row[11])
      val supplierAssessmentAttendedOnTime = stringToBoolean(row[12] as String?)
      val firstActionPlanSubmittedAt = timestampToOffset(row[13])
      val firstActionPlanApprovedAt = timestampToOffset(row[14])
      val approvedActionPlanId = row[15] as UUID?
      val numberOfOutcomes = (row[16] as Int?)?.toLong()
      val endOfServiceReportId = row[17] as UUID?
      val numberOfSessions = row[18] as Int?
      val endRequestedAt = timestampToOffset(row[19])
      val endRequestedReason = row[20] as String?
      val eosrSubmittedAt = timestampToOffset(row[21])
      val concludedAt = timestampToOffset(row[22])
      val completionDeadline = dateToLocalDate(row[23])
      val endOfSentenceDate = dateToLocalDate(row[24])
      records.add(
        ReferralPerformanceReport(
          referralId = referralId,
          referralReference = referralReference,
          contractReference = contractReference,
          organisationId = organisationId,
          currentAssigneeEmail = currentAssigneeEmail,
          crn = crn,
          dateReferralReceived = dateReferralReceived,
          dateSupplierAssessmentFirstArranged = dateSupplierAssessmentFirstArranged,
          dateSupplierAssessmentFirstScheduledFor = dateSupplierAssessmentFirstScheduledFor,
          dateSupplierAssessmentFirstNotAttended = dateSupplierAssessmentFirstNotAttended,
          dateSupplierAssessmentFirstAttended = dateSupplierAssessmentFirstAttended,
          dateSupplierAssessmentFirstCompleted = dateSupplierAssessmentFirstCompleted,
          supplierAssessmentAttendedOnTime = supplierAssessmentAttendedOnTime,
          firstActionPlanSubmittedAt = firstActionPlanSubmittedAt,
          firstActionPlanApprovedAt = firstActionPlanApprovedAt,
          approvedActionPlanId = approvedActionPlanId,
          numberOfOutcomes = numberOfOutcomes,
          endOfServiceReportId = endOfServiceReportId,
          numberOfSessions = numberOfSessions,
          endRequestedAt = endRequestedAt,
          endRequestedReason = endRequestedReason,
          eosrSubmittedAt = eosrSubmittedAt,
          concludedAt = concludedAt,
          completionDeadline = completionDeadline,
          endOfSentenceDate = endOfSentenceDate,
        ),
      )
    }
    return records
  }
  override fun eosrAchievementScore(eosrId: UUID): BigDecimal {
    val query = entityManager.createNativeQuery(eosrScoreQuery())
    query.setParameter("eosrId", eosrId)
    val result = timedResultList(query, "performance_report_eosr_outcome_score") as ArrayList<BigDecimal?>
    if (result != null && result.size > 0) {
      return result.get(0) ?: BigDecimal.ZERO
    } else {
      return BigDecimal.ZERO
    }
  }

  override fun firstAttendanceDate(referralId: UUID): OffsetDateTime? {
    val query = entityManager.createNativeQuery(firstAttendanceDateQuery())
    query.setParameter("referralId", referralId)
    val result = timedResultList(query, "performance_report_first_attendance")
    return timestampToOffset(result.first())
  }

  override fun attendanceCount(referralId: UUID): Integer {
    val query = entityManager.createNativeQuery(attendedAppointmentCountQuery())
    query.setParameter("referralId", referralId)
    val result = timedResultList(query, "performance_report_attendances_count") as ArrayList<Integer>
    return result.get(0)
  }

  private fun timedResultList(query: Query, functionName: String, logImmediately: Boolean = false): List<*> {
    val start = TimeSource.Monotonic.markNow()
    val result = try {
      query.resultList
    } finally {
      if (!logImmediately) {
        sqlTimings.record(functionName, start.elapsedNow())
      }
    }

    if (logImmediately) {
      val elapsed = kv("elapsed", start.elapsedNow().toPerformanceReportString())
      val function = kv("sqlFunction", functionName)
      logger.info("Performance report SQL completed {} {} {}", function, elapsed, kv("rowCount", result.size))
    }

    return result
  }

  private fun timestampToOffset(value: Any?): OffsetDateTime? = when (value) {
    null -> null
    // Interpret the zone-less SQL value as JDBC did before converting it to UTC.
    is LocalDateTime -> Timestamp.valueOf(value).toInstant().atOffset(ZoneOffset.UTC)
    is Timestamp -> value.toInstant().atOffset(ZoneOffset.UTC)
    else -> error("Unexpected performance report timestamp type: ${value.javaClass.name}")
  }

  private fun dateToLocalDate(value: Any?): LocalDate? = when (value) {
    null -> null
    is LocalDate -> value
    is Date -> value.toLocalDate()
    else -> error("Unexpected performance report date type: ${value.javaClass.name}")
  }

  fun stringToBoolean(inStr: String?): Boolean {
    val resolved = inStr ?: "false"
    return resolved.toBoolean()
  }
}
