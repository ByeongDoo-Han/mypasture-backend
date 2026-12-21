package com.example.mypasture.ai.infrastructure

import com.example.mypasture.ai.application.AiCachePort
import com.example.mypasture.ai.domain.GroundedAnswer
import com.example.mypasture.user.application.AccountDeletedEvent
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import java.util.UUID

/** Redis 제거 후 AI 답변 캐시를 두지 않습니다. 매 질문은 원본 AI 흐름으로 처리됩니다. */
@Component
class NoopAiCacheAdapter : AiCachePort {
    override fun get(userId: UUID, question: String, cacheScope: String): GroundedAnswer? = null
    override fun put(userId: UUID, question: String, cacheScope: String, answer: GroundedAnswer) = Unit
    override fun evictUser(userId: UUID) = Unit
}

/** 계정 삭제 트랜잭션이 커밋된 뒤 사용자별 AI 캐시를 최선 노력으로 제거합니다. */
@Component
class AccountDeletedAiCacheListener(private val cache: AiCachePort) {
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onAccountDeleted(event: AccountDeletedEvent) {
        cache.evictUser(event.userId)
    }
}
