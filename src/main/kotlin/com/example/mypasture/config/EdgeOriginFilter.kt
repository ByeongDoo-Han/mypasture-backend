package com.example.mypasture.config

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Cloud Run 공개 주소로 Cloudflare를 우회해 들어온 요청을 거부합니다.
 * Worker가 붙인 비밀 헤더가 있어야 하며, Cloud Run 상태 검사 경로는 예외입니다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class EdgeOriginFilter(
    private val properties: EdgeOriginProperties,
) : OncePerRequestFilter() {
    init {
        require(!properties.enforced || properties.originSecret.isNotBlank()) {
            "app.edge.origin-secret must be set when app.edge.enforced is true"
        }
    }

    private val expected = properties.originSecret.toByteArray(StandardCharsets.UTF_8)

    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        !properties.enforced || request.requestURI.startsWith(HEALTH_PATH_PREFIX)

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, filterChain: FilterChain) {
        val presented = request.getHeader(HEADER)?.toByteArray(StandardCharsets.UTF_8)
        if (presented != null && MessageDigest.isEqual(presented, expected)) {
            filterChain.doFilter(request, response)
            return
        }
        response.status = HttpServletResponse.SC_FORBIDDEN
        response.characterEncoding = StandardCharsets.UTF_8.name()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.writer.write("{\"code\":\"EDGE_REQUIRED\",\"message\":\"api.mypasture.app 주소로 요청해주세요.\"}")
    }

    companion object {
        const val HEADER = "X-Mypasture-Edge"
        private const val HEALTH_PATH_PREFIX = "/actuator/health"
    }
}
