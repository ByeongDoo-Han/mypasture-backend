package com.example.mypasture.worker

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post

/** worker 역할에서 Cloud Scheduler tick이 인증 토큰 없이 매분 작업을 실행하는지 검증합니다. */
@SpringBootTest(properties = ["app.worker.enabled=true", "app.firebase.enabled=false"])
@AutoConfigureMockMvc
class WorkerTickControllerTests(@Autowired private val mockMvc: MockMvc) {
    @Test
    fun `worker tick은 매분 작업을 실행하고 결과를 돌려준다`() {
        mockMvc.post("/internal/worker/tick").andExpect {
            status { isOk() }
            jsonPath("$.ran[?(@ == 'notification-dispatch')]") { exists() }
            jsonPath("$.ran[?(@ == 'rate-limit-cleanup')]") { doesNotExist() }
        }
    }

    @Test
    fun `늦게 도착한 tick은 Cloud Scheduler 예약 시각 기준으로 작업을 고른다`() {
        mockMvc.post("/internal/worker/tick") {
            header("X-CloudScheduler-ScheduleTime", "2026-12-19T03:10:00Z")
        }.andExpect {
            status { isOk() }
            jsonPath("$.ran[?(@ == 'ai-receipt-expire')]") { exists() }
        }
    }
}
