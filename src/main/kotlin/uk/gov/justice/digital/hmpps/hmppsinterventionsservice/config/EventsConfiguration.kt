package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.config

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
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.events.EntityEvent
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.events.EntityEventDispatcher
import java.util.concurrent.ThreadPoolExecutor

@Configuration
class EventsConfiguration(
  @Value($$"${spring.events.concurrency.pool-size}") private val poolSize: Int,
  @Value($$"${spring.events.concurrency.queue-size}") private val queueSize: Int,
) {
  @Bean(name = ["applicationEventMulticaster"])
  fun simpleApplicationEventMulticaster(
    dispatcher: ObjectProvider<EntityEventDispatcher>,
  ): ApplicationEventMulticaster = EntityEventMulticaster(eventTaskExecutor(), dispatcher)

  // Core and max sizes are equal because extra threads are only started once the queue is full.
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
    logger.warn("event executor is saturated (active={}, queued={}, isTerminating={}, shutdown={}); running listener on the publishing thread", e.activeCount, e.queue.size, e.isTerminating, e.isShutdown)
    super.rejectedExecution(r, e)
  }
}

// Processes spring events asynchronously.
//
// Entity events are dispatched after commit, with a separate detached copy for each listener.
class EntityEventMulticaster(
  private val executor: TaskExecutor,
  private val dispatcher: ObjectProvider<EntityEventDispatcher>,
) : SimpleApplicationEventMulticaster() {
  companion object : KLogging()

  init {
    taskExecutor = executor
  }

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
      dispatcher.getObject().dispatch(event) { invokeListener(listener, it) }
    } catch (e: Exception) {
      logger.error("event listener {} failed for {}", listener.javaClass.simpleName, event, e)
    }
  }
}
