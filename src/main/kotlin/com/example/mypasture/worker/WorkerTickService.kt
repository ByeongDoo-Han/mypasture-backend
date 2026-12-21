package com.example.mypasture.worker

import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import org.springframework.scheduling.support.CronExpression
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** Cloud Scheduler tick이 실행할 작업 하나입니다. cron은 Spring 6필드 형식이며 zone 기준으로 판정합니다. */
class ScheduledWork(
    val name: String,
    cron: String,
    val zone: ZoneId = ZoneOffset.UTC,
    val action: suspend () -> Unit,
) {
    val cron: CronExpression = CronExpression.parse(cron)

    fun isDue(minute: Instant): Boolean =
        cron.next(minute.minusSeconds(1).atZone(zone))?.toInstant() == minute
}

data class TickResult(val ran: List<String>, val failed: List<String>)

/** 현재 분에 해당하는 작업을 순서대로 실행하고, 한 작업의 실패가 다른 작업을 막지 않게 합니다. */
class WorkerTickService(private val works: List<ScheduledWork>, private val clock: Clock) {
    fun runDue(now: Instant = clock.instant()): TickResult {
        val minute = now.truncatedTo(ChronoUnit.MINUTES)
        val ran = mutableListOf<String>()
        val failed = mutableListOf<String>()
        works.filter { it.isDue(minute) }.forEach { work ->
            runCatching { runBlocking { work.action() } }
                .onSuccess { ran += work.name }
                .onFailure { failed += work.name; logger.error("Worker job failed: {}", work.name, it) }
        }
        return TickResult(ran, failed)
    }

    companion object { private val logger = LoggerFactory.getLogger(WorkerTickService::class.java) }
}
