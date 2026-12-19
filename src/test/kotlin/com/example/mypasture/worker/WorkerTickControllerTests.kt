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
}
