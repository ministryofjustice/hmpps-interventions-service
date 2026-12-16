package uk.gov.justice.digital.hmpps.hmppsinterventionsservice.config

import com.zaxxer.hikari.HikariDataSource
import mu.KLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.transaction.CannotCreateTransactionException
import java.lang.management.ManagementFactory
import java.lang.management.ThreadInfo
import java.sql.SQLTransientConnectionException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.sql.DataSource

@Component
class ConnectionPoolDiagnostics(
  @Qualifier("mainDataSource") private val dataSource: DataSource,
  @Value($$"${diagnostics.connection-pool.enabled:true}") private val enabled: Boolean,
  @Value($$"${diagnostics.connection-pool.interval-seconds:60}") intervalSeconds: Long,
) {
  companion object : KLogging() {
    private const val MAX_THREADS = 160
    private const val MAX_FRAMES = 64
    private const val FRAMES_PER_LOG = 8
  }

  private val intervalNanos = TimeUnit.SECONDS.toNanos(intervalSeconds.also { require(it > 0) })
  private val lastCapture = AtomicLong(0)

  fun captureIfRelevant(error: Throwable) {
    if (!enabled || !isConnectionFailure(error)) return
    val now = System.nanoTime()
    while (true) {
      val previous = lastCapture.get()
      if (previous != 0L && now - previous < intervalNanos) return
      if (lastCapture.compareAndSet(previous, now)) break
    }

    try {
      capture()
    } catch (e: Exception) {
      logger.error("connection pool diagnostic capture failed", e)
    }
  }

  private fun isConnectionFailure(error: Throwable): Boolean {
    val seen = mutableSetOf<Throwable>()
    var cause: Throwable? = error
    while (cause != null && seen.add(cause)) {
      if (cause is CannotCreateTransactionException || cause is SQLTransientConnectionException) return true
      cause = cause.cause
    }
    return false
  }

  private fun capture() {
    val captureId = UUID.randomUUID()
    val hikari = dataSource as? HikariDataSource
    val pool = hikari?.hikariPoolMXBean
    logger.warn(
      "connection pool diagnostic capture={} total={} active={} idle={} waiting={} max={} minIdle={} connectionTimeoutMs={} leakDetectionMs={}",
      captureId,
      pool?.totalConnections,
      pool?.activeConnections,
      pool?.idleConnections,
      pool?.threadsAwaitingConnection,
      hikari?.maximumPoolSize,
      hikari?.minimumIdle,
      hikari?.connectionTimeout,
      hikari?.leakDetectionThreshold,
    )

    val threads = ManagementFactory.getThreadMXBean()
    val infos = threads.getThreadInfo(threads.allThreadIds, MAX_FRAMES).filterNotNull()
      .filter { it.threadName.startsWith("http-nio-") || it.threadName.startsWith("event-") || it.threadState == Thread.State.BLOCKED || it.hasDatabaseFrame() }
      .sortedWith(
        compareBy(
          {
            when {
              it.hasDatabaseFrame() -> 0
              it.threadName.startsWith("event-") -> 1
              it.threadState == Thread.State.BLOCKED -> 2
              else -> 3
            }
          },
          { it.threadId },
        ),
      )
    logger.warn("connection pool diagnostic capture={} matchingThreads={} capturedThreads={} maxThreads={} maxFrames={}", captureId, infos.size, minOf(infos.size, MAX_THREADS), MAX_THREADS, MAX_FRAMES)
    infos.take(MAX_THREADS).forEach { info ->
      val kind = when {
        info.threadName.startsWith("event-") -> "event"
        info.threadName.startsWith("http-nio-") -> "http"
        info.hasDatabaseFrame() -> "database"
        else -> "blocked"
      }
      val chunks = info.stackTrace.toList().chunked(FRAMES_PER_LOG)
      logger.warn(
        "connection pool diagnostic capture={} threadId={} kind={} state={} lockOwnerId={} frames={} possiblyTruncated={}",
        captureId,
        info.threadId,
        kind,
        info.threadState,
        info.lockOwnerId,
        info.stackTrace.size,
        info.stackTrace.size == MAX_FRAMES,
      )
      chunks.forEachIndexed { index, frames ->
        logger.warn("connection pool diagnostic capture={} threadId={} framesStart={} stack={}", captureId, info.threadId, index * FRAMES_PER_LOG, frames.joinToString(" <- "))
      }
    }
  }

  private fun ThreadInfo.hasDatabaseFrame(): Boolean = stackTrace.any { frame ->
    frame.className.startsWith("com.zaxxer.hikari.") ||
      frame.className.startsWith("org.postgresql.") ||
      frame.className.startsWith("org.hibernate.") ||
      frame.className.startsWith("org.springframework.transaction.") ||
      frame.className.startsWith("org.springframework.orm.jpa.") ||
      frame.className.startsWith("org.springframework.jdbc.")
  }
}
