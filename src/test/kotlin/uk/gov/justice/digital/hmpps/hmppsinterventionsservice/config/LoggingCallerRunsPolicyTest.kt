package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.config

import ch.qos.logback.classic.Logger
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.LoggingMemoryAppender
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class LoggingCallerRunsPolicyTest {
  private val logger = LoggerFactory.getLogger(LoggingCallerRunsPolicy::class.java) as Logger
  private val appender = LoggingMemoryAppender()
  private val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, SynchronousQueue())

  @BeforeEach
  fun attachAppender() {
    appender.start()
    logger.addAppender(appender)
  }

  @AfterEach
  fun cleanup() {
    executor.shutdownNow()
    logger.detachAppender(appender)
    appender.stop()
  }

  @Test
  fun `rejected task runs on caller and logs sampled executor settings`() {
    var executedOn: Thread? = null
    LoggingCallerRunsPolicy().rejectedExecution({ executedOn = Thread.currentThread() }, executor)

    assertThat(executedOn).isSameAs(Thread.currentThread())
    assertThat(appender.logEvents.single().formattedMessage)
      .contains("core=1", "max=1", "queueType=SynchronousQueue", "shutdown=false", "callerRuns=true", "sampled after rejection")
  }

  @Test
  fun `shutdown rejection does not run task and logs caller runs as false`() {
    executor.shutdown()
    var executed = false
    LoggingCallerRunsPolicy().rejectedExecution({ executed = true }, executor)

    assertThat(executed).isFalse()
    assertThat(appender.logEvents.single().formattedMessage).contains("shutdown=true", "callerRuns=false")
  }
}
