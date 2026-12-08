package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.repository

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.Attended
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.reporting.serviceprovider.performance.PerformanceReportSqlTimings
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.AppointmentFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.ReferralFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.RepositoryTest
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

@RepositoryTest
@Import(ReferralPerformanceReportRepositoryImpl::class)
class ReferralPerformanceReportRepositoryTest @Autowired constructor(
  private val entityManager: TestEntityManager,
  private val repository: ReferralPerformanceReportRepository,
) {
  @MockitoBean
  private lateinit var sqlTimings: PerformanceReportSqlTimings

  @Test
  fun `maps timestamps to UTC and preserves date-only values in report rows`() {
    val sentAt = OffsetDateTime.parse("2025-07-08T14:30:00+01:00")
    val sentenceEndDate = LocalDate.of(2025, 12, 31)
    val referral = ReferralFactory(entityManager).createSent(
      sentAt = sentAt,
      relevantSentenceEndDate = sentenceEndDate,
    )
    entityManager.flush()

    val report = repository.serviceProviderReportReferrals(
      sentAt.minusDays(1),
      sentAt.plusDays(1),
      referral.intervention.dynamicFrameworkContract.contractReference,
    ).single()

    assertThat(report.referralId).isEqualTo(referral.id)
    assertThat(report.dateReferralReceived.toInstant()).isEqualTo(sentAt.toInstant())
    assertThat(report.dateReferralReceived.offset).isEqualTo(ZoneOffset.UTC)
    assertThat(report.endOfSentenceDate).isEqualTo(sentenceEndDate)
    assertThat(report.completionDeadline).isNull()
    assertThat(report.dateSupplierAssessmentFirstAttended).isNull()
  }

  @Test
  fun `maps the first attended appointment timestamp to UTC`() {
    val referral = ReferralFactory(entityManager).createSent()
    val appointmentTime = OffsetDateTime.parse("2025-07-09T10:00:00+01:00")
    AppointmentFactory(entityManager).create(
      referral = referral,
      appointmentTime = appointmentTime,
      attended = Attended.YES,
      appointmentFeedbackSubmittedAt = appointmentTime.plusHours(1),
    )
    entityManager.flush()

    val firstAttendance = requireNotNull(repository.firstAttendanceDate(referral.id))
    assertThat(firstAttendance.toInstant()).isEqualTo(appointmentTime.toInstant())
    assertThat(firstAttendance.offset).isEqualTo(ZoneOffset.UTC)
  }
}
