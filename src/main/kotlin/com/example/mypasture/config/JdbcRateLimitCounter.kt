package com.example.mypasture.config

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Instant

/** rate limit 창별 요청 횟수 행입니다. 스키마는 V45 마이그레이션이 만들고, 테스트 H2는 이 매핑으로 만듭니다. */
@Entity
@Table(name = "rate_limit_buckets", indexes = [Index(name = "ix_rate_limit_buckets_expires_at", columnList = "expires_at")])
class RateLimitBucketEntity(
    @Id @Column(name = "bucket_key", length = 200) val bucketKey: String,
    @Column(name = "request_count", nullable = false) val requestCount: Long,
    @Column(name = "expires_at", nullable = false) val expiresAt: Instant,
)

/** Redis 없이 PostgreSQL 행 잠금으로 창별 요청 횟수를 원자적으로 증가시킵니다. */
@Component
class JdbcRateLimitCounter(
    private val jdbc: JdbcTemplate,
    private val transactions: TransactionTemplate,
) {
    fun increment(key: String, expiresAt: Instant): Long {
        repeat(3) {
            incrementExisting(key)?.let { return it }
            try {
                jdbc.update(
                    "INSERT INTO rate_limit_buckets (bucket_key, request_count, expires_at) VALUES (?, 1, ?)",
                    key, Timestamp.from(expiresAt),
                )
                return 1
            } catch (_: DataIntegrityViolationException) {
                // 같은 키의 첫 요청이 동시에 들어와 다른 요청이 먼저 행을 만들었습니다.
            }
        }
        return incrementExisting(key) ?: error("Rate limit bucket could not be created: $key")
    }

    fun deleteExpired(now: Instant): Int =
        jdbc.update("DELETE FROM rate_limit_buckets WHERE expires_at <= ?", Timestamp.from(now))

    /** UPDATE가 잡은 행 잠금을 같은 트랜잭션의 SELECT까지 유지해 다른 요청의 증가분이 섞이지 않게 합니다. */
    private fun incrementExisting(key: String): Long? = transactions.execute {
        val updated = jdbc.update("UPDATE rate_limit_buckets SET request_count = request_count + 1 WHERE bucket_key = ?", key)
        if (updated == 0) null
        else jdbc.queryForObject("SELECT request_count FROM rate_limit_buckets WHERE bucket_key = ?", Long::class.java, key)
    }
}
