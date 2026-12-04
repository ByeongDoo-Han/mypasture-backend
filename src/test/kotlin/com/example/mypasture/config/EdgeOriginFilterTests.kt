package com.example.mypasture.config

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

/** Cloudflare를 우회한 직접 요청은 막고, 비밀 헤더가 있는 요청과 상태 검사는 통과시키는지 검증합니다. */
@SpringBootTest(properties = ["app.edge.enforced=true", "app.edge.origin-secret=test-edge-secret"])
@AutoConfigureMockMvc
class EdgeOriginFilterTests(
    @Autowired private val mockMvc: MockMvc,
) {
    @Test
    fun `비밀 헤더가 없으면 403으로 거부한다`() {
        mockMvc.get(PATH)
            .andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("EDGE_REQUIRED") }
            }
    }

    @Test
    fun `비밀 헤더가 틀리면 403으로 거부한다`() {
        mockMvc.get(PATH) { header(EdgeOriginFilter.HEADER, "wrong") }
            .andExpect { status { isForbidden() } }
    }

    @Test
    fun `비밀 헤더가 맞으면 애플리케이션으로 전달한다`() {
        val response = mockMvc.get(PATH) { header(EdgeOriginFilter.HEADER, "test-edge-secret") }
            .andReturn().response
        assertThat(response.status).isNotEqualTo(403)
    }

    @Test
    fun `Cloud Run 상태 검사는 헤더 없이 통과한다`() {
        mockMvc.get("/actuator/health/liveness").andExpect { status { isOk() } }
    }

    @Test
    fun `강제 모드에서 비밀이 비어 있으면 시작하지 않는다`() {
        assertThatThrownBy { EdgeOriginFilter(EdgeOriginProperties(enforced = true, originSecret = " ")) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    private companion object {
        const val PATH = "/api/v1/edge-origin-probe"
    }
}
