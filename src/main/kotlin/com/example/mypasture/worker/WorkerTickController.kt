package com.example.mypasture.worker

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

/** Cloud Scheduler가 매분 호출합니다. 호출 권한은 worker 서비스의 Cloud Run IAM과 내부 ingress가 제한합니다. */
@RestController
@ConditionalOnProperty(prefix = "app.worker", name = ["enabled"], havingValue = "true")
class WorkerTickController(private val service: WorkerTickService) {
    /** 콜드 스타트나 대기로 늦게 처리돼도 예약된 분의 작업을 고르도록 Scheduler 예약 시각을 우선합니다. */
    @PostMapping("/internal/worker/tick")
    fun tick(@RequestHeader("X-CloudScheduler-ScheduleTime", required = false) scheduleTime: String?): TickResult {
        val scheduled = scheduleTime?.let { runCatching { Instant.parse(it) }.getOrNull() }
        return if (scheduled != null) service.runDue(scheduled) else service.runDue()
    }
}
