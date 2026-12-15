package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service

import com.zaxxer.hikari.HikariDataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.context.transaction.TestTransaction
import org.springframework.transaction.support.TransactionSynchronizationManager
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.AuthUser
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.DeliverySession
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.AssignmentsFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.AuthUserFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.ReferralFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.RepositoryTest
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.ServiceCategoryFactory
import java.util.UUID
import javax.sql.DataSource

@RepositoryTest
// This test commits fixture data to verify connection release; use a disposable database.
@EnabledIfEnvironmentVariable(named = "PROBATION_CASE_INTEGRATION_TESTS", matches = "true")
@Import(ProbationCaseService::class, ProbationCaseReferralLoader::class)
@TestPropertySource(properties = ["spring.jpa.properties.hibernate.enable_lazy_load_no_trans=false"])
class ProbationCaseServiceIntegrationTest @Autowired constructor(
  private val entityManager: TestEntityManager,
  private val service: ProbationCaseService,
  private val dataSource: DataSource,
) {
  @MockitoBean
  private lateinit var referralService: ReferralService

  @MockitoBean
  private lateinit var authService: HMPPSAuthService

  @MockitoBean
  private lateinit var deliverySessionService: DeliverySessionService

  @Test
  fun `loads referral details before making external calls without a transaction or connection`() {
    val crn = "X${UUID.randomUUID().toString().take(6)}"
    val assignee = AuthUserFactory(entityManager).createSP()
    val category = ServiceCategoryFactory(entityManager).create(name = "Accommodation")
    val referral = ReferralFactory(entityManager).createSent(
      serviceUserCRN = crn,
      assignments = AssignmentsFactory(entityManager).createInOrder(assignee),
      selectedServiceCategories = mutableSetOf(category),
    )
    val referralId = referral.id.toString()
    val createdBy = referral.createdBy.copy()
    val sentBy = referral.sentBy?.copy()
    val responsibleOfficer = ResponsibleProbationPractitioner("Responsible", "ro@example.org", null, null, "Officer")
    val userDetail = UserDetail("First", "user@example.org", "Last")
    entityManager.flush()
    TestTransaction.flagForCommit()
    TestTransaction.end()

    fun assertConnectionReleased() {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse()
      assertThat((dataSource as HikariDataSource).hikariPoolMXBean.activeConnections).isZero()
    }

    whenever(referralService.getResponsibleProbationPractitioner(any<String>(), anyOrNull(), any(), any())).thenAnswer {
      assertConnectionReleased()
      responsibleOfficer
    }
    whenever(authService.getUserDetail(any<AuthUser>())).thenAnswer {
      assertConnectionReleased()
      userDetail
    }

    val result = service.getProbationCaseDetails(crn)

    assertThat(result).hasSize(1)
    assertThat(result.single().id).isEqualTo(referralId)
    assertThat(result.single().serviceCategories).containsExactly("Accommodation")
    assertThat(result.single().referringOfficer).isEqualTo("First Last")
    assertThat(result.single().serviceProviderUser).isEqualTo("First Last")
    assertThat(result.single().responsibleOfficer).isEqualTo("Responsible Officer")
    verify(referralService).getResponsibleProbationPractitioner(eq(crn), eq(sentBy), eq(createdBy), any())
    verify(authService, times(1)).getUserDetail(createdBy)
    verify(authService, times(1)).getUserDetail(assignee)
  }

  @Test
  fun `appointment lookup retains its transaction`() {
    val crn = "Y${UUID.randomUUID().toString().take(6)}"
    val referral = ReferralFactory(entityManager).createSent(serviceUserCRN = crn)
    val referralId = referral.id
    entityManager.flush()
    TestTransaction.flagForCommit()
    TestTransaction.end()
    whenever(deliverySessionService.getSessions(referralId)).thenAnswer {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue()
      emptyList<DeliverySession>()
    }

    val result = service.getAppointmentLocationDetails(crn)

    assertThat(result).hasSize(1)
    assertThat(result.single().referral.id).isEqualTo(referralId)
    assertThat(result.single().appointments).isEmpty()
  }
}
