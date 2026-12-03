package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.config

import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import mu.KLogging
import org.springframework.aop.support.AopUtils
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.ApplicationEventMulticaster
import org.springframework.context.event.SimpleApplicationEventMulticaster
import org.springframework.core.ResolvableType
import org.springframework.core.task.TaskExecutor
import org.springframework.orm.jpa.SharedEntityManagerCreator
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.events.EntityEvent
import java.util.concurrent.ThreadPoolExecutor

@Configuration
class EventsConfiguration(
  @Value($$"${spring.events.concurrency.pool-size}") private val poolSize: Int,
  @Value($$"${spring.events.concurrency.queue-size}") private val queueSize: Int,
) {
  @Bean(name = ["applicationEventMulticaster"])
  fun simpleApplicationEventMulticaster(
    transactionManager: ObjectProvider<PlatformTransactionManager>,
    entityManagerFactory: ObjectProvider<EntityManagerFactory>,
  ): ApplicationEventMulticaster = EntityEventMulticaster(eventTaskExecutor(), transactionManager, entityManagerFactory)

  // Each listener of an EntityEvent holds a database connection while it runs, so the pool size caps how many
  // connections events can use. Core and max sizes are equal because extra threads are only started once the
  // queue is full.
  private fun eventTaskExecutor(): ThreadPoolTaskExecutor = ThreadPoolTaskExecutor().apply {
    corePoolSize = poolSize
    maxPoolSize = poolSize
    queueCapacity = queueSize
    setThreadNamePrefix("event-")
    setRejectedExecutionHandler(LoggingCallerRunsPolicy())
    afterPropertiesSet()
  }
}

class LoggingCallerRunsPolicy : ThreadPoolExecutor.CallerRunsPolicy() {
  companion object : KLogging()

  override fun rejectedExecution(r: Runnable, e: ThreadPoolExecutor) {
    logger.warn("event executor is saturated (active={}, queued={}); running listener on the publishing thread", e.activeCount, e.queue.size)
    super.rejectedExecution(r, e)
  }
}

// Processes spring events asynchronously.
//
// Events carrying JPA entities (EntityEvent) are only dispatched once the publishing transaction commits, and each
// listener runs in its own transaction with a copy of the event whose entities are loaded in that transaction.
// This stops listeners lazy-loading through the publisher's Hibernate session from another thread (which Hibernate 7
// does not allow), so event handling does not depend on the spring.jpa.open-in-view setting, and means listeners see
// committed data.
// The transaction manager and entity manager factory are looked up lazily, as the multicaster is created early on.
class EntityEventMulticaster(
  private val executor: TaskExecutor,
  private val transactionManager: ObjectProvider<PlatformTransactionManager>,
  private val entityManagerFactory: ObjectProvider<EntityManagerFactory>,
) : SimpleApplicationEventMulticaster() {
  companion object : KLogging()

  init {
    taskExecutor = executor
  }

  // REQUIRES_NEW only matters when a saturated executor runs the listener on the publishing thread, inside afterCommit:
  // joining the (already committed) publishing transaction there would silently discard the listener's writes.
  // On event threads there is no outer transaction, so it behaves like REQUIRED and uses a single connection.
  private val transactionTemplate by lazy {
    TransactionTemplate(transactionManager.getObject()).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }
  }
  private val entityManager: EntityManager by lazy { SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory.getObject()) }

  override fun multicastEvent(event: ApplicationEvent, eventType: ResolvableType?) {
    if (event !is EntityEvent) {
      super.multicastEvent(event, eventType)
      return
    }

    val listeners = getApplicationListeners(event, eventType ?: ResolvableType.forInstance(event))
    val dispatch = {
      listeners.forEach { listener ->
        if (listensForEntityEvents(listener)) {
          executor.execute { invokeWithReloadedEvent(listener, event) }
        } else {
          // generic listeners (e.g. spring's own) don't use the entities, so get the event as published
          executor.execute { invokeListener(listener, event as ApplicationEvent) }
        }
      }
    }

    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      TransactionSynchronizationManager.registerSynchronization(
        object : TransactionSynchronization {
          override fun afterCommit() = dispatch()
        },
      )
    } else {
      dispatch()
    }
  }

  private fun listensForEntityEvents(listener: ApplicationListener<*>): Boolean {
    val declaredEventType = ResolvableType.forClass(AopUtils.getTargetClass(listener)).`as`(ApplicationListener::class.java).getGeneric().resolve()
    return declaredEventType != null && EntityEvent::class.java.isAssignableFrom(declaredEventType)
  }

  private fun invokeWithReloadedEvent(listener: ApplicationListener<*>, event: EntityEvent) {
    try {
      transactionTemplate.executeWithoutResult { invokeListener(listener, event.reloadIn(entityManager)) }
    } catch (e: Exception) {
      logger.error("event listener {} failed for {}", listener.javaClass.simpleName, event, e)
    }
  }
}
