package com.example.mypasture.worker

import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals

/** Cloud Scheduler가 매분 호출할 때 현재 분에 해당하는 작업만 실행하는지 검증합니다. */
class WorkerTickServiceTests {
    private val ran = mutableListOf<String>()
    private fun work(name: String, cron: String, zone: ZoneId = ZoneOffset.UTC, action: () -> Unit = {}) =
        ScheduledWork(name, cron, zone) { ran += name; action() }

    private val works = listOf(
        work("minutely", "0 * * * * *"),
        work("hourly", "0 0 * * * *"),
        work("quarter", "0 */15 * * * *"),
        work("seoul-18", "0 0 18 * * *", ZoneId.of("Asia/Seoul")),
        work("utc-0310", "0 10 3 * * *"),
    )
    private val service = WorkerTickService(works, Clock.systemUTC())

    @Test
    fun `정각에는 매분·매시·15분 작업이 함께 돈다`() {
        val result = service.runDue(Instant.parse("2026-12-19T03:00:00Z"))
        assertEquals(listOf("minutely", "hourly", "quarter"), result.ran)
    }

    @Test
    fun `초 단위는 내려서 그 분의 매분 작업만 돈다`() {
        assertEquals(listOf("minutely"), service.runDue(Instant.parse("2026-12-19T03:07:30Z")).ran)
    }

    @Test
    fun `Asia Seoul 18시 작업은 09시 UTC에 돈다`() {
        assertEquals(listOf("minutely", "hourly", "quarter", "seoul-18"), service.runDue(Instant.parse("2026-12-19T09:00:00Z")).ran)
    }

    @Test
    fun `UTC 03시10분 작업은 03시10분 UTC에 돈다`() {
        assertEquals(listOf("minutely", "utc-0310"), service.runDue(Instant.parse("2026-12-19T03:10:00Z")).ran)
    }

    @Test
    fun `작업 하나가 예외를 던져도 나머지는 실행되고 실패 이름이 남는다`() {
        val failing = WorkerTickService(
            listOf(work("boom", "0 * * * * *") { error("boom") }, work("after", "0 * * * * *")),
            Clock.systemUTC(),
        )
        val result = failing.runDue(Instant.parse("2026-12-19T03:07:00Z"))
        assertEquals(listOf("after"), result.ran)
        assertEquals(listOf("boom"), result.failed)
        assertEquals(listOf("boom", "after"), ran)
    }
}
