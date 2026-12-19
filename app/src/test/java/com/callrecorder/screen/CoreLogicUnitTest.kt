package com.callrecorder.screen

import com.callrecorder.screen.recorder.PendingRecordingSession
import com.callrecorder.screen.recorder.PendingSessionKind
import com.callrecorder.screen.recorder.PendingSessionStore
import com.callrecorder.screen.sponsor.FeedbackStore
import com.callrecorder.screen.sponsor.SponsorManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CoreLogicUnitTest {

    @get:Rule
    val tmpFolder = TemporaryFolder()

    @Test
    fun sponsorCelebrationLevelsFollowDoublingMilestones() {
        assertEquals(0, SponsorManager.computeCelebrationLevel(0L))
        assertEquals(0, SponsorManager.computeCelebrationLevel(999L))
        assertEquals(1, SponsorManager.computeCelebrationLevel(1000L))  // ¥10
        assertEquals(2, SponsorManager.computeCelebrationLevel(2000L))  // ¥20
        assertEquals(3, SponsorManager.computeCelebrationLevel(4000L))  // ¥40
        assertEquals(4, SponsorManager.computeCelebrationLevel(8000L))  // ¥80
        assertEquals(5, SponsorManager.computeCelebrationLevel(16000L)) // ¥160
        assertEquals(1000L, SponsorManager.nextMilestoneFen(300L))
        assertEquals(2000L, SponsorManager.nextMilestoneFen(1000L))
        assertEquals(4000L, SponsorManager.nextMilestoneFen(2500L))
    }

    @Test
    fun pendingSessionStoreRoundTripsMultipleConcurrentSessions() {
        val s1 = PendingRecordingSession(
            sessionId = "call_a_001",
            kind = PendingSessionKind.REPLAY_REVIEW,
            replayDirPath = "/tmp/session_call_a_001",
            segmentPaths = listOf("/tmp/session_call_a_001/seg_0001.mp4", "/tmp/session_call_a_001/seg_0002.mp4"),
            suggestedFileName = "CallRec_Replay_A.mp4",
            durationSec = 185L,
            createdAtMs = 1700000001000L
        )
        val s2 = PendingRecordingSession(
            sessionId = "call_b_002",
            kind = PendingSessionKind.SINGLE_SAVE_RETRY,
            singleOrMergedFilePath = "/tmp/session_call_b_002/ShizukuRec_B.mp4",
            suggestedFileName = "CallRec_Auto_B.mp4",
            durationSec = 60L,
            createdAtMs = 1700000009000L,
            lastError = "disk full"
        )

        val json = PendingSessionStore.serializeSessions(listOf(s1, s2))
        val restored = PendingSessionStore.deserializeSessions(json)
        assertEquals(2, restored.size)
        assertEquals("call_a_001", restored[0].sessionId)
        assertEquals(PendingSessionKind.REPLAY_REVIEW, restored[0].kind)
        assertEquals(2, restored[0].segmentPaths.size)
        assertEquals("call_b_002", restored[1].sessionId)
        assertEquals(PendingSessionKind.SINGLE_SAVE_RETRY, restored[1].kind)
        assertEquals("disk full", restored[1].lastError)
    }

    @Test
    fun pendingSessionFiltersTinyOrMissingFiles() {
        val tinyFile = tmpFolder.newFile("tiny.mp4").apply { writeBytes(ByteArray(128)) }
        val validFile = tmpFolder.newFile("valid.mp4").apply { writeBytes(ByteArray(32_768)) }

        val broken = PendingRecordingSession(
            sessionId = "broken",
            kind = PendingSessionKind.CRASH_RECOVERED,
            segmentPaths = listOf(tinyFile.absolutePath, File(tmpFolder.root, "missing.mp4").absolutePath)
        )
        assertFalse(broken.hasRecoverableMedia())
        assertTrue(broken.validSegmentFiles().isEmpty())

        val recoverable = PendingRecordingSession(
            sessionId = "good",
            kind = PendingSessionKind.CRASH_RECOVERED,
            segmentPaths = listOf(tinyFile.absolutePath, validFile.absolutePath)
        )
        assertTrue(recoverable.hasRecoverableMedia())
        assertEquals(1, recoverable.validSegmentFiles().size)
        assertEquals(validFile.absolutePath, recoverable.validSegmentFiles().first().absolutePath)
    }

    @Test
    fun feedbackCategoryLabelsCoverAllValues() {
        assertTrue(FeedbackStore.categoryLabel("BUG").contains("Bug"))
        assertTrue(FeedbackStore.categoryLabel("SUGGESTION").contains("建议"))
        assertTrue(FeedbackStore.categoryLabel("UX").contains("体验"))
        assertTrue(FeedbackStore.categoryLabel("UNKNOWN").contains("其他"))
    }
}
