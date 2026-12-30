package cn.nynu.campusdemo.feature.cats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiNativeReply
import cn.nynu.campusdemo.feature.cats.MimiReceiptEffect
import cn.nynu.campusdemo.feature.cats.MimiUploadCapability
import cn.nynu.campusdemo.feature.cats.MimiUploadEnqueueResult
import cn.nynu.campusdemo.feature.cats.mimiReceiptEffectsForLegacyKind
import cn.nynu.campusdemo.feature.cats.mimiUploadProbeCapability
import cn.nynu.campusdemo.feature.cats.mimiUploadProbeRetryDelayMs

class MimiReceiptEffectTest {
    @Test fun legacyKindsMapToStructuredEffectsOnlyAtReadBoundary() {
        assertTrue(MimiReceiptEffect.ArchiveMutation in mimiReceiptEffectsForLegacyKind("审核"))
        assertTrue(MimiReceiptEffect.ArchiveMutation in mimiReceiptEffectsForLegacyKind("照片投稿"))
        assertTrue(MimiReceiptEffect.UpsertRecord in mimiReceiptEffectsForLegacyKind("照片投稿"))
        assertEquals(setOf(MimiReceiptEffect.UpsertRecord), mimiReceiptEffectsForLegacyKind("信息纠错"))
        assertEquals(setOf(MimiReceiptEffect.RevokeTicket), mimiReceiptEffectsForLegacyKind("撤销纠错"))
        assertTrue(mimiReceiptEffectsForLegacyKind("投票").isEmpty())
        assertTrue(mimiReceiptEffectsForLegacyKind("未知文案").isEmpty())
    }

    @Test fun enqueueResultDrivesDraftClearWithoutParsingMessage() {
        val scheduled = MimiUploadEnqueueResult.Enqueued(3, scheduled = true)
        assertTrue(scheduled.accepted)
        assertEquals("已加入 3 张照片，正在上传。", scheduled.message)
        val pending = MimiUploadEnqueueResult.Enqueued(2, scheduled = false)
        assertTrue(pending.accepted)
        assertTrue(pending.message.contains("已保存，等待调度上传"))
        // 即使提示文案被改写，结果类型仍决定草稿是否清空。
        val rejected = MimiUploadEnqueueResult.Rejected("已加入 0 张照片")
        assertFalse(rejected.accepted)
        assertEquals("已加入 0 张照片", rejected.message)
    }

    @Test fun probeCapabilityIsThreeStateAndRetryBudgetIsBounded() {
        assertEquals(MimiUploadCapability.Supported,
            mimiUploadProbeCapability(MimiNativeReply.Json(org.json.JSONObject().put("photo_upload_idempotency", true))))
        assertEquals(MimiUploadCapability.Unsupported,
            mimiUploadProbeCapability(MimiNativeReply.Json(org.json.JSONObject().put("photo_upload_idempotency", false))))
        assertEquals(MimiUploadCapability.Unsupported,
            mimiUploadProbeCapability(MimiNativeReply.Json(org.json.JSONObject())))
        // Network/timeout/5xx/429/unknown are transient: never downgrade on these.
        assertEquals(MimiUploadCapability.Unknown, mimiUploadProbeCapability(null))
        assertEquals(MimiUploadCapability.Unknown,
            mimiUploadProbeCapability(MimiNativeReply.Failure("unavailable", "timeout")))
        assertEquals(MimiUploadCapability.Unknown,
            mimiUploadProbeCapability(MimiNativeReply.Failure("x", "x", 503)))
        assertEquals(MimiUploadCapability.Unknown,
            mimiUploadProbeCapability(MimiNativeReply.Failure("x", "x", 429)))
        assertEquals(MimiUploadCapability.Unknown,
            mimiUploadProbeCapability(MimiNativeReply.Failure("x", "x", 408)))
        // Explicit client errors (e.g. endpoint/capability not supported) are deterministic.
        assertEquals(MimiUploadCapability.Unsupported,
            mimiUploadProbeCapability(MimiNativeReply.Failure("x", "x", 404)))

        assertEquals(30_000L, mimiUploadProbeRetryDelayMs(1))
        assertEquals(60_000L, mimiUploadProbeRetryDelayMs(2))
        assertEquals(120_000L, mimiUploadProbeRetryDelayMs(3))
        assertEquals(null, mimiUploadProbeRetryDelayMs(0))
        assertEquals(null, mimiUploadProbeRetryDelayMs(4))
    }
}
