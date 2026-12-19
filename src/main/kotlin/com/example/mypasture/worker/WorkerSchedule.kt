package com.example.mypasture.worker

import com.example.mypasture.ai.infrastructure.AiAnswerHistoryCleanupJob
import com.example.mypasture.ai.infrastructure.AiConversationCleanupJob
import com.example.mypasture.ai.infrastructure.AiRequestReceiptMaintenanceJob
import com.example.mypasture.ai.infrastructure.AiUsageLogCleanupJob
import com.example.mypasture.ai.infrastructure.BibleEmbeddingIndexWorker
import com.example.mypasture.auth.infrastructure.AuthTokenCleanupJob
import com.example.mypasture.bible.infrastructure.BibleCommentaryGenerationWorker
import com.example.mypasture.billing.application.BillingVerificationSchedule
import com.example.mypasture.config.DailyWordProperties
import com.example.mypasture.config.JdbcRateLimitCounter
import com.example.mypasture.daily_word.infrastructure.DailyWordGenerationWorker
import com.example.mypasture.daily_word.infrastructure.DailyWordIncidentEmailWorker
import com.example.mypasture.daily_word.infrastructure.DailyWordIncidentMonitor
import com.example.mypasture.daily_word.infrastructure.DailyWordRotationWorker
import com.example.mypasture.notification.infrastructure.NotificationDispatchJob
import com.example.mypasture.prayer.infrastructure.PrayerNotificationDispatchJob
import com.example.mypasture.quiet_time.application.QuietTimePastureMembershipService
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

private const val EVERY_MINUTE = "0 * * * * *"

/**
 * worker 역할에서만 Cloud Scheduler tick이 실행할 작업 목록을 만듭니다.
 * 각 작업은 Spring proxy를 거쳐 호출되므로 기존 @Transactional과 활성화 조건이 그대로 적용됩니다.
 */
@Configuration
@ConditionalOnProperty(prefix = "app.worker", name = ["enabled"], havingValue = "true")
class WorkerSchedule {
    @Bean
    fun workerTickService(
        dailyWord: DailyWordProperties,
        rateLimit: JdbcRateLimitCounter,
        notification: ObjectProvider<NotificationDispatchJob>,
        prayer: ObjectProvider<PrayerNotificationDispatchJob>,
        authCleanup: ObjectProvider<AuthTokenCleanupJob>,
        incidentEmail: ObjectProvider<DailyWordIncidentEmailWorker>,
        incidentMonitor: ObjectProvider<DailyWordIncidentMonitor>,
        generation: ObjectProvider<DailyWordGenerationWorker>,
        rotation: ObjectProvider<DailyWordRotationWorker>,
        commentary: ObjectProvider<BibleCommentaryGenerationWorker>,
        embedding: ObjectProvider<BibleEmbeddingIndexWorker>,
        receipts: ObjectProvider<AiRequestReceiptMaintenanceJob>,
        conversations: ObjectProvider<AiConversationCleanupJob>,
        history: ObjectProvider<AiAnswerHistoryCleanupJob>,
        usage: ObjectProvider<AiUsageLogCleanupJob>,
        billing: ObjectProvider<BillingVerificationSchedule>,
        pastures: ObjectProvider<QuietTimePastureMembershipService>,
    ): WorkerTickService {
        val works = buildList {
            notification.ifAvailable { add(ScheduledWork("notification-dispatch", EVERY_MINUTE) { it.dispatch() }) }
            prayer.ifAvailable { add(ScheduledWork("prayer-notification", "0 */15 * * * *") { it.dispatch() }) }
            authCleanup.ifAvailable { add(ScheduledWork("auth-token-cleanup", "0 0 * * * *") { it.cleanup() }) }
            incidentEmail.ifAvailable { add(ScheduledWork("daily-word-incident-email", EVERY_MINUTE) { it.deliver() }) }
            incidentMonitor.ifAvailable { add(ScheduledWork("daily-word-incident-detection", dailyWord.incidentDetectionCron) { it.detect() }) }
            generation.ifAvailable {
                add(ScheduledWork("daily-word-generation-queue", dailyWord.generationCron, ZoneId.of(dailyWord.generationZone)) { it.queueTomorrow() })
                add(ScheduledWork("daily-word-generation-drain", EVERY_MINUTE) { it.processNext() })
            }
            rotation.ifAvailable { add(ScheduledWork("daily-word-rotation", EVERY_MINUTE) { it.prepare() }) }
            commentary.ifAvailable { add(ScheduledWork("bible-commentary-generation", EVERY_MINUTE) { it.processNext() }) }
            embedding.ifAvailable { add(ScheduledWork("bible-embedding-index", EVERY_MINUTE) { it.indexNextBatch() }) }
            receipts.ifAvailable {
                add(ScheduledWork("ai-receipt-stale", EVERY_MINUTE) { it.failStalePendingRequests() })
                add(ScheduledWork("ai-receipt-expire", "0 10 3 * * *") { it.removeExpiredRequestData() })
            }
            conversations.ifAvailable { add(ScheduledWork("ai-conversation-cleanup", "0 20 3 * * *") { it.deleteExpiredConversations() }) }
            history.ifAvailable { add(ScheduledWork("ai-history-cleanup", "0 30 3 * * *") { it.deleteExpired() }) }
            usage.ifAvailable { add(ScheduledWork("ai-usage-cleanup", "0 40 3 * * *") { it.deleteExpiredUsageLogs() }) }
            billing.ifAvailable { add(ScheduledWork("billing-verification", EVERY_MINUTE) { it.run() }) }
            pastures.ifAvailable { add(ScheduledWork("qt-pasture-expire-pending", EVERY_MINUTE) { it.expirePendingNames() }) }
            add(ScheduledWork("rate-limit-cleanup", "0 5 * * * *") { rateLimit.deleteExpired(Instant.now()) })
        }
        return WorkerTickService(works, Clock.systemUTC())
    }
}
