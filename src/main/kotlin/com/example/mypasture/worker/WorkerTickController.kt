package com.example.mypasture.worker

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController

/** Cloud Scheduler가 매분 호출합니다. 호출 권한은 worker 서비스의 Cloud Run IAM과 내부 ingress가 제한합니다. */
@RestController
@ConditionalOnProperty(prefix = "app.worker", name = ["enabled"], havingValue = "true")
class WorkerTickController(private val service: WorkerTickService) {
    @PostMapping("/internal/worker/tick")
    fun tick(): TickResult = service.runDue()
}
