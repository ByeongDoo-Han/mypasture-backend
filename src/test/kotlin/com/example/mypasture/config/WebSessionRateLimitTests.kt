package com.example.mypasture.config

import com.example.mypasture.auth.presentation.WebSessionCookie
import jakarta.servlet.http.Cookie
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 비로그인 공개 화면의 세션 탐색이 로그인 시도 한도를 소모하지 않고, 한도·저장소 장애 응답이 유지되는지 검증합니다. */
class WebSessionRateLimitTests {
    private val counter = mock(JdbcRateLimitCounter::class.java)

    @Test
    fun `익명 확인 요청은 제한을 건너뛰고 쿠키를 통한 갱신은 횟수를 제한한다`() {
        val filter = RequestRateLimitFilter(counter, RateLimitProperties(enabled = true))
        val request = MockHttpServletRequest("POST", "/api/v1/auth/web/refresh")
        assertTrue(skips(filter, request))
        request.setCookies(Cookie(WebSessionCookie.NAME, "test-refresh"))
        assertFalse(skips(filter, request))
        request.setRequestURI("/api/v1/auth/web/session")
        assertFalse(skips(filter, request))
    }

    @Test
    fun `한도를 넘으면 429와 Retry-After를 반환한다`() {
        `when`(counter.increment(anyString(), any(Instant::class.java) ?: Instant.EPOCH)).thenReturn(21L)
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()
        RequestRateLimitFilter(counter, RateLimitProperties(enabled = true)).doFilter(login(), response, chain)
        assertEquals(429, response.status)
        assertEquals("60", response.getHeader("Retry-After"))
        assertNull(chain.request)
    }

    @Test
    fun `저장소 예외이고 failClosed면 503 RATE_LIMIT_UNAVAILABLE을 반환한다`() {
        `when`(counter.increment(anyString(), any(Instant::class.java) ?: Instant.EPOCH)).thenThrow(IllegalStateException("db down"))
        val response = MockHttpServletResponse()
        RequestRateLimitFilter(counter, RateLimitProperties(enabled = true, failClosed = true)).doFilter(login(), response, MockFilterChain())
        assertEquals(503, response.status)
        assertTrue(response.contentAsString.contains("RATE_LIMIT_UNAVAILABLE"))
    }

    private fun login() = MockHttpServletRequest("POST", "/api/v1/auth/login").apply { remoteAddr = "203.0.113.7" }

    private fun skips(filter: RequestRateLimitFilter, request: HttpServletRequest): Boolean {
        val method = RequestRateLimitFilter::class.java.getDeclaredMethod("shouldNotFilter", HttpServletRequest::class.java)
        method.isAccessible = true
        return method.invoke(filter, request) as Boolean
    }
}
