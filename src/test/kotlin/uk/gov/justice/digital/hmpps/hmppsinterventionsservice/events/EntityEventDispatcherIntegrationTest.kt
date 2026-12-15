package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.events

import com.microsoft.applicationinsights.TelemetryClient
import com.zaxxer.hikari.HikariDataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.context.ApplicationListener
import org.springframework.context.annotation.Import
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.context.transaction.TestTransaction
import org.springframework.transaction.support.TransactionSynchronizationManager
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.authorization.ServiceProviderAccessScopeMapper
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.authorization.ServiceProviderAccessScopeResolver
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.authorization.UserTypeChecker
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.config.ConnectionPoolDiagnostics
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.config.EntityEventMulticaster
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.AppointmentType
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.AuthUser
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.PersonCurrentLocationType
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.entity.ReferralLocation
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.jpa.repository.ReferralLocationRepository
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service.HMPPSAuthService
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service.Prisoner
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service.ReferralConcludedState
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service.listeners.CustodyLocationWriter
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.service.notifications.CaseNoteReferralLoader
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.ActionPlanFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.AppointmentFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.AssignmentsFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.AuthUserFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.EndOfServiceReportFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.ReferralFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.ReferralServiceUserFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.RepositoryTest
import java.time.LocalDate
import java.util.UUID
import javax.sql.DataSource

@RepositoryTest
// These tests commit fixture data to exercise after-commit delivery; use a disposable database.
@EnabledIfEnvironmentVariable(named = "EVENT_INTEGRATION_TESTS", matches = "true")
@Import(
  EntityEventDispatcher::class,
  EntityEventLoader::class,
  CaseNoteReferralLoader::class,
  CustodyLocationWriter::class,
  ServiceProviderAccessScopeMapper::class,
  ServiceProviderAccessScopeResolver::class,
  UserTypeChecker::class,
)
@TestPropertySource(properties = ["spring.jpa.properties.hibernate.enable_lazy_load_no_trans=false"])
class EntityEventDispatcherIntegrationTest @Autowired constructor(
  private val entityManager: TestEntityManager,
  private val dispatcher: EntityEventDispatcher,
  private val caseNoteReferralLoader: CaseNoteReferralLoader,
  private val custodyLocationWriter: CustodyLocationWriter,
  private val referralLocationRepository: ReferralLocationRepository,
  private val dataSource: DataSource,
  private val scopeMapper: ServiceProviderAccessScopeMapper,
) {
  @MockitoBean
  private lateinit var authService: HMPPSAuthService

  @MockitoBean
  private lateinit var telemetryClient: TelemetryClient

  class ReferralRecordingListener : ApplicationListener<ReferralEvent> {
    val received = mutableListOf<Pair<UUID, Boolean>>()

    override fun onApplicationEvent(event: ReferralEvent) {
      received.add(event.referral.id to TransactionSynchronizationManager.isActualTransactionActive())
    }
  }

  @Test
  fun `loads listener data separately and suspends the publishing transaction`() {
    val user = AuthUserFactory(entityManager).create()
    val referral = ReferralFactory(entityManager).createSent(
      assignments = AssignmentsFactory(entityManager).createInOrder(user),
      endRequestedBy = user,
    )
    referral.serviceUserData = ReferralServiceUserFactory(entityManager).create(firstName = "Test", lastName = "Person", referral = referral)
    val actionPlan = ActionPlanFactory(entityManager).createApproved(referral = referral)
    val appointment = AppointmentFactory(entityManager).create(referral = referral, appointmentFeedbackSubmittedBy = user)
    val report = EndOfServiceReportFactory(entityManager).create(referral = referral, submittedBy = user)
    entityManager.flush()
    TestTransaction.flagForCommit()
    TestTransaction.end()

    val events = listOf(
      ReferralEvent(this, ReferralEventType.SENT, referral, "url", mapOf("updater" to user)),
      ReferralEndingEvent(this, ReferralConcludedState.COMPLETED, referral, "url"),
      ReferralConcludedEvent(this, ReferralConcludedState.COMPLETED, referral, "url"),
      ActionPlanEvent(this, ActionPlanEventType.APPROVED, actionPlan, "url"),
      AppointmentEvent(this, AppointmentEventType.APPOINTMENT_FEEDBACK_RECORDED, appointment, "url", true, AppointmentType.SUPPLIER_ASSESSMENT),
      EndOfServiceReportEvent(this, EndOfServiceReportEventType.SUBMITTED, report, "url"),
      CreateCaseNoteEvent(this, UUID.randomUUID(), user, "url", referral.id, true),
    )

    dispatcher.dispatch(events.first()) {
      assertThat((dataSource as HikariDataSource).hikariPoolMXBean.activeConnections).isZero()
    }

    TestTransaction.start()
    events.forEach { event ->
      dispatcher.dispatch(event) { loaded ->
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse()
        val loadedReferral = when (loaded) {
          is ReferralEvent -> loaded.referral.also { assertThat((loaded.data["updater"] as AuthUser).userName).isEqualTo(user.userName) }
          is ReferralEndingEvent -> loaded.referral
          is ReferralConcludedEvent -> loaded.referral
          is ActionPlanEvent -> loaded.actionPlan.referral.also { assertThat(loaded.actionPlan.approvedBy?.userName).isNotNull() }
          is AppointmentEvent -> loaded.appointment.referral.also { assertThat(loaded.appointment.appointmentFeedbackSubmittedBy?.userName).isEqualTo(user.userName) }
          is EndOfServiceReportEvent -> loaded.endOfServiceReport.referral.also { assertThat(loaded.endOfServiceReport.submittedBy?.userName).isEqualTo(user.userName) }
          is CreateCaseNoteEvent -> {
            assertThat(loaded.sentBy.userName).isEqualTo(user.userName)
            null
          }
          else -> error("Unexpected event $loaded")
        }
        loadedReferral?.let {
          assertThat(it.serviceUserData?.firstName).isEqualTo("Test")
          assertThat(it.currentAssignee?.userName).isEqualTo(user.userName)
          assertThat(it.intervention.dynamicFrameworkContract.primeProvider.name).isNotEmpty()
          assertThat(it.intervention.dynamicFrameworkContract.contractType.name).isNotEmpty()
          assertThat(it.endRequestedBy?.userName).isEqualTo(user.userName)
        }

        @Test
        fun `caller runs delivery after commit without joining the completed transaction`() {
          val referral = ReferralFactory(entityManager).createSent()
          entityManager.flush()
          val provider = mock<ObjectProvider<EntityEventDispatcher>>()
          whenever(provider.getObject()).thenReturn(dispatcher)
          val multicaster = EntityEventMulticaster(
            SyncTaskExecutor(),
            provider,
            mock<ObjectProvider<ConnectionPoolDiagnostics>>().also { whenever(it.getObject()).thenReturn(mock()) },
          )
          val listener = ReferralRecordingListener()
          multicaster.addApplicationListener(listener)
          multicaster.multicastEvent(ReferralEvent(this, ReferralEventType.SENT, referral, "url"))
          assertThat(listener.received).isEmpty()

          TestTransaction.flagForCommit()
          TestTransaction.end()

          assertThat(listener.received).containsExactly(referral.id to false)
        }

        @Test
        fun `case note referral is detached and custody updates are committed separately`() {
          val user = AuthUserFactory(entityManager).create()
          val referral = ReferralFactory(entityManager).createSent(assignments = AssignmentsFactory(entityManager).createInOrder(user))
          val location = ReferralLocation(
            id = UUID.randomUUID(),
            referral = referral,
            type = PersonCurrentLocationType.CUSTODY,
            prisonId = "ABC",
            expectedReleaseDate = null,
            expectedReleaseDateMissingReason = null,
            expectedProbationOffice = null,
            expectedProbationOfficeUnknownReason = null,
          )
          entityManager.persist(location)
          entityManager.flush()
          TestTransaction.flagForCommit()
          TestTransaction.end()

          val loaded = caseNoteReferralLoader.load(referral.id)!!
          assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse()
          assertThat(loaded.currentAssignee?.userName).isEqualTo(user.userName)
          assertThat(loaded.intervention.dynamicFrameworkContract.subcontractorProviders.size).isGreaterThanOrEqualTo(0)

          val date = LocalDate.of(2030, 1, 2)
          val prisoner = Prisoner("ABC", "A1234AA", date, date, date, date, date, date, date, date)
          assertThat(custodyLocationWriter.update(referral.id, prisoner)).isTrue()

          TestTransaction.start()
          val updated = referralLocationRepository.findByReferralId(referral.id)!!
          assertThat(updated.nomisPrisonId).isEqualTo("ABC")
          assertThat(updated.nomisReleaseDate).isEqualTo(date)
          assertThat(updated.nomisDischargeDate).isEqualTo(date)
        }

        @Test
        fun `service provider access fetches auth groups before acquiring a database connection`() {
          val user = AuthUserFactory(entityManager).createSP()
          val referral = ReferralFactory(entityManager).createSent()
          val contract = referral.intervention.dynamicFrameworkContract
          val contractReference = contract.contractReference
          val providerId = contract.primeProvider.id
          entityManager.flush()
          TestTransaction.flagForCommit()
          TestTransaction.end()

          whenever(authService.getUserGroups(user)).thenAnswer {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse()
            assertThat((dataSource as HikariDataSource).hikariPoolMXBean.activeConnections).isZero()
            listOf("INT_SP_$providerId", "INT_CR_$contractReference")
          }

          val scope = scopeMapper.fromUser(user)
          assertThat(scope.serviceProviders.map { it.id }).contains(providerId)
          assertThat(scope.contracts.map { it.contractReference }).contains(contractReference)
        }
      }
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue()
    }
  }
}
