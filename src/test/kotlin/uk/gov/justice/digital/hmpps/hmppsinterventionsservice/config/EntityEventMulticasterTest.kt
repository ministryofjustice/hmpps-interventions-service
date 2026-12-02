package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.config

import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.SimpleTransactionStatus
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.events.EntityEvent

class EntityEventMulticasterTest {
  class TestEntityEvent(source: Any, val reloaded: Boolean = false) :
    ApplicationEvent(source),
    EntityEvent {
    override fun reloadIn(entityManager: EntityManager) = TestEntityEvent(source, reloaded = true)
  }

  class RecordingListener(private val fail: Boolean = false) : ApplicationListener<TestEntityEvent> {
    val received = mutableListOf<TestEntityEvent>()
    override fun onApplicationEvent(event: TestEntityEvent) {
      received.add(event)
      if (fail) throw RuntimeException("listener failed")
    }
  }

  private val transactionManager = mock<PlatformTransactionManager>().also {
    whenever(it.getTransaction(any())).thenReturn(SimpleTransactionStatus())
  }
  private val multicaster = EntityEventMulticaster(
    SyncTaskExecutor(),
    mock<ObjectProvider<PlatformTransactionManager>>().also { whenever(it.getObject()).thenReturn(transactionManager) },
    mock<ObjectProvider<EntityManagerFactory>>().also { whenever(it.getObject()).thenReturn(mock()) },
  )

  @AfterEach
  fun clearTransactionSynchronization() {
    TransactionSynchronizationManager.clear()
  }

  @Test
  fun `dispatches a reloaded event in a new transaction when published outside a transaction`() {
    val listener = RecordingListener()
    multicaster.addApplicationListener(listener)

    multicaster.multicastEvent(TestEntityEvent(this))

    assertThat(listener.received).hasSize(1)
    assertThat(listener.received.single().reloaded).isTrue()
    verify(transactionManager).getTransaction(any())
    verify(transactionManager).commit(any())
  }

  @Test
  fun `only dispatches an event published inside a transaction after it commits`() {
    val listener = RecordingListener()
    multicaster.addApplicationListener(listener)
    TransactionSynchronizationManager.initSynchronization()
    TransactionSynchronizationManager.setActualTransactionActive(true)

    multicaster.multicastEvent(TestEntityEvent(this))

    assertThat(listener.received).isEmpty()
    verify(transactionManager, never()).getTransaction(any())

    TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCommit() }

    assertThat(listener.received).hasSize(1)
    assertThat(listener.received.single().reloaded).isTrue()
  }

  @Test
  fun `does not dispatch an event published inside a transaction that does not commit`() {
    val listener = RecordingListener()
    multicaster.addApplicationListener(listener)
    TransactionSynchronizationManager.initSynchronization()
    TransactionSynchronizationManager.setActualTransactionActive(true)

    multicaster.multicastEvent(TestEntityEvent(this))
    TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK) }

    assertThat(listener.received).isEmpty()
  }

  @Test
  fun `a failing listener does not stop other listeners or propagate to the publisher`() {
    val failing = RecordingListener(fail = true)
    val other = RecordingListener()
    multicaster.addApplicationListener(failing)
    multicaster.addApplicationListener(other)

    assertDoesNotThrow { multicaster.multicastEvent(TestEntityEvent(this)) }

    assertThat(failing.received).hasSize(1)
    assertThat(other.received).hasSize(1)
  }
}
