package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.config

import ch.qos.logback.classic.Logger
import com.zaxxer.hikari.HikariDataSource
import com.zaxxer.hikari.HikariPoolMXBean
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.slf4j.LoggerFactory
import org.springframework.transaction.CannotCreateTransactionException
import uk.gov.justice.digital.hmpps.hmppsinterventionsservice.util.LoggingMemoryAppender
import java.sql.SQLTransientConnectionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

class ConnectionPoolDiagnosticsTest {
  private val logger = LoggerFactory.getLogger(ConnectionPoolDiagnostics::class.java) as Logger
  private val appender = LoggingMemoryAppender()

  @BeforeEach
  fun attachAppender() {
    appender.start()
    logger.addAppender(appender)
  }

  @AfterEach
  fun detachAppender() {
    logger.detachAppender(appender)
    appender.stop()
  }

  @Test
  fun `disabled diagnostics and unrelated exceptions do not capture`() {
    val dataSource = mock<DataSource>()
    ConnectionPoolDiagnostics(dataSource, false, 60).captureIfRelevant(CannotCreateTransactionException("failure"))
    ConnectionPoolDiagnostics(dataSource, true, 60).captureIfRelevant(IllegalStateException("failure"))

    assertThat(appender.logEvents).isEmpty()
  }

  @Test
  fun `nested connection failure captures pool metrics and correlated stacks without exception contents`() {
    val pool = mock<HikariPoolMXBean>()
    whenever(pool.totalConnections).thenReturn(50)
    whenever(pool.activeConnections).thenReturn(49)
    whenever(pool.idleConnections).thenReturn(1)
    whenever(pool.threadsAwaitingConnection).thenReturn(7)
    val dataSource = mock<HikariDataSource>()
    whenever(dataSource.hikariPoolMXBean).thenReturn(pool)
    whenever(dataSource.maximumPoolSize).thenReturn(50)
    whenever(dataSource.minimumIdle).thenReturn(10)
    whenever(dataSource.connectionTimeout).thenReturn(5000)
    whenever(dataSource.leakDetectionThreshold).thenReturn(30000)
    val diagnostics = ConnectionPoolDiagnostics(dataSource, true, 60)
    val current = Thread.currentThread()
    val previousName = current.name
    try {
      current.name = "event-private-name"
      diagnostics.captureIfRelevant(RuntimeException("private outer", SQLTransientConnectionException("private SQL parameters")))
      diagnostics.captureIfRelevant(CannotCreateTransactionException("second failure"))
    } finally {
      current.name = previousName
    }

    val messages = appender.logEvents.map { it.formattedMessage }
    val snapshot = messages.single { it.contains("total=") }
    assertThat(snapshot).contains("total=50 active=49 idle=1 waiting=7 max=50 minIdle=10 connectionTimeoutMs=5000 leakDetectionMs=30000")
    val captureId = Regex("capture=([a-f0-9-]+)").find(snapshot)!!.groupValues[1]
    assertThat(messages).allMatch { it.contains("capture=$captureId") }
    assertThat(messages).anyMatch { it.contains("threadId=${current.id} kind=event") }
    assertThat(messages).anyMatch { it.contains("threadId=${current.id} framesStart=0 stack=") }
    assertThat(messages.joinToString()).doesNotContain("private", "second failure")
  }

  @Test
  fun `concurrent failures produce one capture per interval`() {
    val diagnostics = ConnectionPoolDiagnostics(mock<DataSource>(), true, 60)
    val executor = Executors.newFixedThreadPool(8)
    val start = CountDownLatch(1)
    try {
      val tasks = (1..8).map {
        executor.submit {
          start.await()
          diagnostics.captureIfRelevant(CannotCreateTransactionException("failure"))
        }
      }
      start.countDown()
      tasks.forEach { it.get(30, TimeUnit.SECONDS) }
    } finally {
      executor.shutdownNow()
    }

    assertThat(appender.logEvents.count { it.formattedMessage.contains("total=") }).isEqualTo(1)
  }
}
