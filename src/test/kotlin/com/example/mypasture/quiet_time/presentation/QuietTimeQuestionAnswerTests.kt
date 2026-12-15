package com.example.mypasture.quiet_time.presentation

import com.example.mypasture.auth.domain.uniqueTestNickname

import com.fasterxml.jackson.databind.JsonNode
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

/** QT 질문별 답변의 참여 권한, 최신 상태 저장과 조회를 검증하는 통합 테스트입니다. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = ["app.firebase.enabled=false"])
class QuietTimeQuestionAnswerTests(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val objectMapper: ObjectMapper,
) {
    @Test
    fun `참여자는 답변 한 건을 게시 수정하고 목자는 이를 볼 수 있다`() {
        val fixture = createJoinedSession()

        saveAnswer(fixture.sessionId, fixture.memberToken, "MEDITATION", 0, "처음에는 염려를 내려놓기로 했습니다.")
            .andExpect {
                status { isOk() }
                jsonPath("$.authorDisplayName") { value("목원 한나") }
                jsonPath("$.questionCategory") { value("MEDITATION") }
                jsonPath("$.questionIndex") { value(0) }
                jsonPath("$.questionText") { isNotEmpty() }
            }

        saveAnswer(fixture.sessionId, fixture.memberToken, "MEDITATION", 0, "기도로 염려를 맡기겠습니다.")
            .andExpect {
                status { isOk() }
                jsonPath("$.content") { value("기도로 염려를 맡기겠습니다.") }
            }

        mockMvc.get("/api/v1/quiet-time/sessions/${fixture.sessionId}/answers") {
            header("Authorization", "Bearer ${fixture.leaderToken}")
        }.andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].content") { value("기도로 염려를 맡기겠습니다.") }
            jsonPath("$[0].userId") { value(fixture.memberUserId.toString()) }
        }
    }

    @Test
    fun `외부인은 모임 답변을 읽거나 게시할 수 없다`() {
        val fixture = createJoinedSession()
        val outsider = createUser("외부인")

        mockMvc.get("/api/v1/quiet-time/sessions/${fixture.sessionId}/answers") {
            header("Authorization", "Bearer ${outsider.token}")
        }.andExpect {
            status { isForbidden() }
            jsonPath("$.code") { value("QUIET_TIME_PARTICIPATION_REQUIRED") }
        }

        saveAnswer(fixture.sessionId, outsider.token, "OBSERVATION", 0, "볼 수 없는 답변")
            .andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("QUIET_TIME_PARTICIPATION_REQUIRED") }
            }
    }

    @Test
    fun `잘못된 질문 번호를 거부한다`() {
        val fixture = createJoinedSession()

        saveAnswer(fixture.sessionId, fixture.memberToken, "SHARING", 99, "없는 질문의 답변")
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_QUIET_TIME_REQUEST") }
            }
    }

    private fun saveAnswer(
        sessionId: UUID,
        token: String,
        category: String,
        questionIndex: Int,
        content: String,
    ) = mockMvc.put("/api/v1/quiet-time/sessions/$sessionId/answers/$category/$questionIndex") {
        header("Authorization", "Bearer $token")
        contentType = MediaType.APPLICATION_JSON
        this.content = objectMapper.writeValueAsString(mapOf("content" to content))
    }

    private fun createJoinedSession(): Fixture {
        val leader = createUser("큐티리더")
        val member = createUser("목원한나")
        val pastureResult = mockMvc.post("/api/v1/quiet-time/pastures") {
            header("Authorization", "Bearer ${leader.token}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"name":"실시간 큐티 목장","leaderName":"큐티 리더"}"""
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

        mockMvc.post("/api/v1/quiet-time/offline/${session["offlineCode"].asText()}/join") {
            header("Authorization", "Bearer ${member.token}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"displayName":"목원 한나","deviceId":"${UUID.randomUUID()}"}"""
        }.andExpect { status { isOk() } }

        return Fixture(
            sessionId = UUID.fromString(session["id"].asText()),
            leaderToken = leader.token,
            memberToken = member.token,
            memberUserId = member.userId,
        )
    }

    private fun createUser(displayName: String): UserSession {
        val email = "qt-answer-${UUID.randomUUID()}@example.com"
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
        val response: JsonNode = objectMapper.readTree(loginResult.response.contentAsString)
        val token = response["token"].asText()
        val userId = objectMapper.readTree(
            String(java.util.Base64.getUrlDecoder().decode(token.split(".")[1])),
        )["sub"].asText()
        return UserSession(UUID.fromString(userId), token)
    }

    private data class UserSession(val userId: UUID, val token: String)

    private data class Fixture(
        val sessionId: UUID,
        val leaderToken: String,
        val memberToken: String,
        val memberUserId: UUID,
    )
}
