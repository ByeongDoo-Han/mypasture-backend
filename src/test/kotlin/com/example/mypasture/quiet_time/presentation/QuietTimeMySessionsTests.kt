package com.example.mypasture.quiet_time.presentation

import com.example.mypasture.auth.domain.uniqueTestNickname
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** 내가 만들었거나 참여한 QT 모임 목록의 역할·집계·권한을 검증하는 통합 테스트입니다. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = ["app.firebase.enabled=false"])
class QuietTimeMySessionsTests(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val objectMapper: ObjectMapper,
) {
    @Test
    fun `모임장은 만든 모임을 HOST로, 참여자는 PARTICIPANT로 본다`() {
        val fixture = createJoinedSession()
        saveAnswer(fixture.sessionId, fixture.memberToken, "MEDITATION", 0, "염려를 내려놓겠습니다.")

        mockMvc.get("/api/v1/quiet-time/sessions/mine") {
            header("Authorization", "Bearer ${fixture.leaderToken}")
        }.andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].sessionId") { value(fixture.sessionId.toString()) }
            jsonPath("$[0].role") { value("HOST") }
            jsonPath("$[0].title") { value("함께 나누는 큐티") }
            jsonPath("$[0].pastureName") { value("내 모임 목장") }
            jsonPath("$[0].qrStatus") { value("OPEN") }
            jsonPath("$[0].passageReference") { isNotEmpty() }
            jsonPath("$[0].participantCount") { value(1) }
            jsonPath("$[0].answerCount") { value(1) }
            jsonPath("$[0].myAnswerCount") { value(0) }
        }

        mockMvc.get("/api/v1/quiet-time/sessions/mine") {
            header("Authorization", "Bearer ${fixture.memberToken}")
        }.andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].role") { value("PARTICIPANT") }
            jsonPath("$[0].offlineCode") { value(fixture.offlineCode) }
            jsonPath("$[0].myAnswerCount") { value(1) }
        }
    }

    @Test
    fun `직접 참여한 모임장도 한 번만 HOST로 나온다`() {
        val fixture = createJoinedSession()
        join(fixture.offlineCode, fixture.leaderToken, "큐티 리더")

        mockMvc.get("/api/v1/quiet-time/sessions/mine") {
            header("Authorization", "Bearer ${fixture.leaderToken}")
        }.andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].role") { value("HOST") }
            jsonPath("$[0].participantCount") { value(2) }
        }
    }

    @Test
    fun `관계없는 사용자는 빈 목록을 받는다`() {
        createJoinedSession()
        val outsider = createUser("외부인")

        mockMvc.get("/api/v1/quiet-time/sessions/mine") {
            header("Authorization", "Bearer ${outsider.token}")
        }.andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(0) }
        }
    }

    @Test
    fun `size 범위를 벗어나면 400`() {
        val user = createUser("범위확인")
        listOf("0", "51").forEach { size ->
            mockMvc.get("/api/v1/quiet-time/sessions/mine") {
                header("Authorization", "Bearer ${user.token}")
                param("size", size)
            }.andExpect { status { isBadRequest() } }
        }
    }

    @Test
    fun `인증 없이 요청하면 401`() {
        mockMvc.get("/api/v1/quiet-time/sessions/mine").andExpect { status { isUnauthorized() } }
    }

    private fun saveAnswer(sessionId: UUID, token: String, category: String, questionIndex: Int, content: String) =
        mockMvc.put("/api/v1/quiet-time/sessions/$sessionId/answers/$category/$questionIndex") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            this.content = objectMapper.writeValueAsString(mapOf("content" to content))
        }.andExpect { status { isOk() } }

    private fun join(offlineCode: String, token: String, displayName: String) {
        mockMvc.post("/api/v1/quiet-time/offline/$offlineCode/join") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"displayName":"$displayName","deviceId":"${UUID.randomUUID()}"}"""
        }.andExpect { status { isOk() } }
    }

    private fun createJoinedSession(): Fixture {
        val leader = createUser("큐티리더")
        val member = createUser("목원한나")
        val pastureResult = mockMvc.post("/api/v1/quiet-time/pastures") {
            header("Authorization", "Bearer ${leader.token}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"내 모임 목장","leaderName":"큐티 리더"}"""
        }.andExpect { status { isOk() } }.andReturn()
        val pastureId = objectMapper.readTree(pastureResult.response.contentAsString)["id"].asText()
        val startsAt = Instant.now().plusSeconds(30)
        val sessionResult = mockMvc.post("/api/v1/quiet-time/pastures/$pastureId/sessions") {
            header("Authorization", "Bearer ${leader.token}")
            contentType = MediaType.APPLICATION_JSON
            content =
                """
                {
                  "title": "함께 나누는 큐티",
                  "theme": "불안",
                  "meetingDate": "${LocalDate.now()}",
                  "meetingStartsAt": "$startsAt",
                  "meetingEndsAt": "${startsAt.plus(1, ChronoUnit.HOURS)}",
                  "joinStartsAt": "${Instant.now().minusSeconds(60)}"
                }
                """.trimIndent()
        }.andExpect { status { isOk() } }.andReturn()
        val session = objectMapper.readTree(sessionResult.response.contentAsString)
        val offlineCode = session["offlineCode"].asText()
        join(offlineCode, member.token, "목원 한나")

        return Fixture(UUID.fromString(session["id"].asText()), offlineCode, leader.token, member.token)
    }

    private fun createUser(displayName: String): UserSession {
        val email = "qt-mine-${UUID.randomUUID()}@example.com"
        val password = "password123!"
        mockMvc.post("/api/v1/auth/signup") {
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(
                mapOf("email" to email, "password" to password, "displayName" to uniqueTestNickname(displayName)),
            )
        }.andExpect { status { isCreated() } }
        val loginResult = mockMvc.post("/api/v1/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = objectMapper.writeValueAsString(mapOf("email" to email, "password" to password))
        }.andExpect { status { isOk() } }.andReturn()
        val token = objectMapper.readTree(loginResult.response.contentAsString)["token"].asText()
        return UserSession(token)
    }

    private data class UserSession(val token: String)

    private data class Fixture(
        val sessionId: UUID,
        val offlineCode: String,
        val leaderToken: String,
        val memberToken: String,
    )
}
