package com.example.mypasture.config

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.assertEquals

/** PostgreSQL rate limit 저장소가 키별 횟수를 동시 요청에서도 정확히 세는지 검증합니다. */
@SpringBootTest
class JdbcRateLimitCounterTests(@Autowired private val counter: JdbcRateLimitCounter) {
    private val expiresAt = Instant.now().plusSeconds(60)

    @Test
    fun `같은 키는 호출마다 1씩 증가한다`() {
        assertEquals(listOf(1L, 2L, 3L), (1..3).map { counter.increment("same-key", expiresAt) })
    }

    @Test
    fun `다른 키는 독립적이다`() {
        counter.increment("key-a", expiresAt)
        assertEquals(1L, counter.increment("key-b", expiresAt))
    }

    @Test
    fun `동시 첫 요청 8개는 1부터 8까지 한 번씩 받는다`() {
        val pool = Executors.newFixedThreadPool(8)
        try {
            val counts = pool.invokeAll((1..8).map { Callable { counter.increment("race-key", expiresAt) } }).map { it.get() }
            assertEquals((1L..8L).toList(), counts.sorted())
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `만료 행만 지운다`() {
        val now = Instant.now()
        counter.increment("expired-key", now.minusSeconds(1))
        counter.increment("live-key", now.plusSeconds(60))
        assertEquals(1, counter.deleteExpired(now))
        assertEquals(2L, counter.increment("live-key", now.plusSeconds(60)))
    }
}
