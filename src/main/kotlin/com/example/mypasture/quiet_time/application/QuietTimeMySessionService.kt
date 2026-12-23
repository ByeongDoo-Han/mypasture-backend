package com.example.mypasture.quiet_time.application

import com.example.mypasture.quiet_time.domain.QuietTimeQrStatus
import com.example.mypasture.quiet_time.domain.QuietTimeSessionEntity
import com.example.mypasture.quiet_time.infrastructure.QuietTimeParticipantRepository
import com.example.mypasture.quiet_time.infrastructure.QuietTimeQrInvitationRepository
import com.example.mypasture.quiet_time.infrastructure.QuietTimeQuestionAnswerRepository
import com.example.mypasture.quiet_time.infrastructure.QuietTimeSessionCountProjection
import com.example.mypasture.quiet_time.infrastructure.QuietTimeSessionRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

enum class MyQuietTimeSessionRole { HOST, PARTICIPANT }

/** 내 QT 모임 목록 한 줄: 모임 정보와 역할, 참여·답변 집계를 담습니다. */
data class MyQuietTimeSessionView(
    val session: QuietTimeSessionEntity,
    val offlineCode: String,
    val qrStatus: QuietTimeQrStatus,
    val role: MyQuietTimeSessionRole,
    val participantCount: Long,
    val answerCount: Long,
    val myAnswerCount: Long,
)

/** 사용자가 만들었거나 참여한 QT 모임을 최근 순으로 모아 돌려줍니다. */
@Service
class QuietTimeMySessionService(
    private val sessionRepository: QuietTimeSessionRepository,
    private val participantRepository: QuietTimeParticipantRepository,
    private val answerRepository: QuietTimeQuestionAnswerRepository,
    private val qrInvitationRepository: QuietTimeQrInvitationRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    @Transactional(readOnly = true)
    fun list(userId: UUID, size: Int): List<MyQuietTimeSessionView> {
        require(size in 1..MAX_SIZE) { "size는 1 이상 ${MAX_SIZE} 이하여야 합니다." }
        val page = PageRequest.of(0, size)
        val managed = sessionRepository.findManagedBy(userId, page)
        val joined = participantRepository.findSessionsJoinedBy(userId, page)
        val managedIds = managed.map { it.id }.toSet()
        val sessions = (managed + joined)
            .distinctBy { it.id }
            .sortedByDescending { it.meetingStartsAt }
            .take(size)
        if (sessions.isEmpty()) return emptyList()

        val ids = sessions.map { it.id }
        val participants = participantRepository.countGroupedBySessionIds(ids).toMap()
        val answers = answerRepository.countGroupedBySessionIds(ids).toMap()
        val mine = answerRepository.countMineGroupedBySessionIds(ids, userId).toMap()
        val now = Instant.now(clock)
        return sessions.mapNotNull { session ->
            // shortcut: 세션당 초대 조회 1회(최대 50), 목록이 느려지면 배치 조회로 바꾼다.
            val invitation = qrInvitationRepository.findTopBySessionIdOrderByCreatedAtDesc(session.id)
                ?: return@mapNotNull null
            MyQuietTimeSessionView(
                session = session,
                offlineCode = invitation.offlineCode,
                qrStatus = invitation.statusAt(now),
                role = if (session.id in managedIds || session.isManagedBy(userId)) {
                    MyQuietTimeSessionRole.HOST
                } else {
                    MyQuietTimeSessionRole.PARTICIPANT
                },
                participantCount = participants[session.id] ?: 0,
                answerCount = answers[session.id] ?: 0,
                myAnswerCount = mine[session.id] ?: 0,
            )
        }
    }

    private fun List<QuietTimeSessionCountProjection>.toMap() = associate { it.sessionId to it.total }

    companion object {
        const val MAX_SIZE = 50
    }
}
