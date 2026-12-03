package com.example.mypasture.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Cloudflare Worker를 거친 요청만 받도록 하는 공유 비밀 설정입니다.
 * `enforced`가 꺼져 있으면 헤더를 검사하지 않아 단계적으로 전환할 수 있습니다.
 */
@ConfigurationProperties("app.edge")
data class EdgeOriginProperties(
    val enforced: Boolean = false,
    val originSecret: String = "",
)
