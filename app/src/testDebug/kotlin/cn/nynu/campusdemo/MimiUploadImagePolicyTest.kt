package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.FEEDBACK_UPLOAD_POLICY
import cn.nynu.campusdemo.feature.cats.MIMI_UPLOAD_MAX_BYTES
import cn.nynu.campusdemo.feature.cats.MIMI_UPLOAD_POLICY
import cn.nynu.campusdemo.feature.cats.MIMI_UPLOAD_QUALITIES
import cn.nynu.campusdemo.feature.cats.MimiNativeHttp
import cn.nynu.campusdemo.feature.cats.MimiNativeOperation
import cn.nynu.campusdemo.feature.cats.MimiNativeProtocol
import cn.nynu.campusdemo.feature.cats.MimiPanelCat
import cn.nynu.campusdemo.feature.cats.uploadInitialSize
import cn.nynu.campusdemo.feature.cats.encodeUploadJpegLadder
import cn.nynu.campusdemo.feature.cats.jpegHasNoPrivateMetadata
import cn.nynu.campusdemo.feature.cats.stripJpegMetadataSegments
import cn.nynu.campusdemo.feature.cats.encodeUploadDataUrl
import cn.nynu.campusdemo.feature.cats.maxImageData
import cn.nynu.campusdemo.feature.cats.mimiPanelIsImageData
import cn.nynu.campusdemo.feature.cats.mimiPanelUploadBody

class MimiUploadImagePolicyTest {
    @Test fun mimiSubmissionPolicyMatchesNewLadderAndLimits() {
        assertEquals(1_707, MIMI_UPLOAD_POLICY.maxEdge)
        assertEquals(1_048_576, MIMI_UPLOAD_POLICY.maxBytes)
        assertEquals(listOf(92, 88, 84, 80, 75, 70, 65, 60, 55), MIMI_UPLOAD_POLICY.qualities)
        assertNull(MIMI_UPLOAD_POLICY.maxPasses)
        assertFalse(MIMI_UPLOAD_POLICY.lastResortOverLimit)
        // 反馈图片维持原有 240 KiB 规则与旧质量阶梯。
        assertEquals(1_280, FEEDBACK_UPLOAD_POLICY.maxEdge)
        assertEquals(240 * 1024, FEEDBACK_UPLOAD_POLICY.maxBytes)
        assertEquals(listOf(70, 64, 58, 52, 46, 40, 34), FEEDBACK_UPLOAD_POLICY.qualities)
        assertEquals(4, FEEDBACK_UPLOAD_POLICY.maxPasses)
        assertTrue(FEEDBACK_UPLOAD_POLICY.lastResortOverLimit)
    }

    @Test fun initialSizeCapsLongestEdgeAt1707AndNeverUpscalesSmallImages() {
        assertEquals(listOf(1707, 1280), uploadInitialSize(4000, 3000, 1707)!!.toList())
        assertEquals(listOf(1280, 1707), uploadInitialSize(3000, 4000, 1707)!!.toList())
        assertEquals(listOf(1707, 1707), uploadInitialSize(2000, 2000, 1707)!!.toList())
        // 小图原尺寸返回，不放大。
        assertEquals(listOf(800, 600), uploadInitialSize(800, 600, 1707)!!.toList())
        assertEquals(listOf(100, 80), uploadInitialSize(100, 80, 1707)!!.toList())
    }

    @Test fun ladderTriesQualitiesInOrderAndStopsAtFirstWithinLimit() {
        val calls = ArrayList<Triple<Int, Int, Int>>()
        val oversize = ByteArray(MIMI_UPLOAD_MAX_BYTES + 1)
        val fits = ByteArray(MIMI_UPLOAD_MAX_BYTES)
        val result = encodeUploadJpegLadder(MIMI_UPLOAD_POLICY, 1000, 800) { w, h, q ->
            calls.add(Triple(w, h, q))
            if (q == 92) oversize else fits
        }
        assertNotNull(result)
        result!!
        assertEquals(88, result.quality)
        assertEquals(0, result.pass)
        assertEquals(1000, result.width)
        assertEquals(800, result.height)
        assertEquals(MIMI_UPLOAD_MAX_BYTES, result.bytes.size)
        assertEquals(listOf(92, 88), calls.map { it.third })
        assertTrue(calls.all { it.first == 1000 && it.second == 800 })
    }

    @Test fun ladderAcceptsExactlyOneMiBAndRejectsOneByteOver() {
        val exact = encodeUploadJpegLadder(MIMI_UPLOAD_POLICY, 900, 600) { _, _, _ -> ByteArray(1_048_576) }
        assertNotNull(exact)
        assertEquals(1_048_576, exact!!.bytes.size)
        assertEquals(92, exact.quality)

        val calls = ArrayList<Int>()
        val shrunk = encodeUploadJpegLadder(MIMI_UPLOAD_POLICY, 900, 600) { w, h, q ->
            calls.add(q)
            // 首轮所有质量都多 1 字节而超限；缩小到 765x510 后立即合规。
            if (w == 900) ByteArray(1_048_577) else ByteArray(1_000_000)
        }
        assertNotNull(shrunk)
        assertEquals(MIMI_UPLOAD_QUALITIES + MIMI_UPLOAD_QUALITIES.first(), calls)
        assertEquals(765, shrunk!!.width)
        assertEquals(510, shrunk.height)
        assertEquals(92, shrunk.quality)
        assertEquals(1, shrunk.pass)
        assertEquals(1_000_000, shrunk.bytes.size)
    }

    @Test fun ladderKeepsShrinkingProportionallyBeyondOldFourPassesUntilItFits() {
        val calls = ArrayList<Triple<Int, Int, Int>>()
        val oversize = ByteArray(MIMI_UPLOAD_MAX_BYTES + 1)
        val fits = ByteArray(MIMI_UPLOAD_MAX_BYTES - 1)
        val result = encodeUploadJpegLadder(MIMI_UPLOAD_POLICY, 1707, 1280) { w, h, q ->
            calls.add(Triple(w, h, q))
            if (w <= 900) fits else oversize
        }
        assertNotNull(result)
        result!!
        assertTrue(result.bytes.size <= MIMI_UPLOAD_MAX_BYTES)
        assertTrue(result.width <= 900)
        // 1707→1451→1233→1048→891：超过旧版 4 轮限制后继续缩小才成功。
        assertEquals(4, result.pass)
        assertEquals(891, result.width)
        assertEquals(668, result.height)
        assertEquals(92, result.quality)
        // 每轮从 92 开始，全部质量失败后才缩小进入下一轮。
        val qualitiesPerPass = calls.chunked(MIMI_UPLOAD_QUALITIES.size).map { chunk -> chunk.map { it.third } }
        assertEquals(5, qualitiesPerPass.size)
        assertTrue(qualitiesPerPass.dropLast(1).all { it == MIMI_UPLOAD_QUALITIES })
        assertEquals(listOf(92), qualitiesPerPass.last())
        val widths = calls.chunked(MIMI_UPLOAD_QUALITIES.size).map { it.first().first }
        assertEquals(listOf(1707, 1451, 1233, 1048), widths.dropLast(1))
        // 每轮保持比例（四舍五入误差内）。
        for (i in 1 until widths.size) {
            val expected = Math.round(widths[i - 1] * 0.85).toInt()
            assertEquals(expected, widths[i])
        }
    }

    @Test fun mimiLadderNeverReturnsOversizeWhenShrinkingCannotSatisfyLimit() {
        val calls = ArrayList<Triple<Int, Int, Int>>()
        val oversize = ByteArray(MIMI_UPLOAD_MAX_BYTES + 1)
        val result = encodeUploadJpegLadder(MIMI_UPLOAD_POLICY, 1707, 1280) { w, h, q ->
            calls.add(Triple(w, h, q))
            oversize
        }
        // 缩到最小边限制仍超限时必须失败，绝不能兜底返回超限图片。
        assertNull(result)
        assertTrue(calls.size > 4 * MIMI_UPLOAD_QUALITIES.size)
        val dims = calls.map { it.first to it.second }.distinct()
        assertTrue(dims.all { it.first >= 120 && it.second >= 120 })
        assertTrue(dims.zipWithNext().all { (a, b) -> b.first <= a.first && b.second <= a.second })
        assertEquals(132, dims.last().second)
    }

    @Test fun feedbackPolicyKeepsLegacyFallbackBehavior() {
        val calls = ArrayList<Triple<Int, Int, Int>>()
        val kept = ByteArray(300_000) // 大于 240 KiB，但旧规则允许作为最后兜底
        val result = encodeUploadJpegLadder(FEEDBACK_UPLOAD_POLICY, 2000, 1500) { w, h, q ->
            calls.add(Triple(w, h, q))
            kept
        }
        assertNotNull(result)
        result!!
        assertEquals(300_000, result.bytes.size)
        assertEquals(34, result.quality)
        assertEquals(3, result.pass)
        assertEquals(4 * 7, calls.size)
        assertEquals(1280, calls.first().first)
    }

    @Test fun jpegMetadataScannerAllowsFreshlyEncodedJpegAndRejectsExifOrComments() {
        fun segment(marker: Int, payload: ByteArray): ByteArray {
            val len = payload.size + 2
            return byteArrayOf(0xFF.toByte(), marker.toByte(), (len shr 8).toByte(), (len and 0xFF).toByte()) + payload
        }
        fun jpeg(vararg extra: ByteArray): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
            out.write(segment(0xE0, "JFIF\u0000\u0001\u0001".toByteArray()))
            for (s in extra) out.write(s)
            out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02)) // SOS
            out.write(0x12) // entropy byte placeholder
            out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte())) // EOI
            return out.toByteArray()
        }
        assertTrue(jpegHasNoPrivateMetadata(jpeg()))
        assertFalse(jpegHasNoPrivateMetadata(jpeg(segment(0xE1, "Exif\u0000\u0000GPS".toByteArray()))))
        assertFalse(jpegHasNoPrivateMetadata(jpeg(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x04, 0x41, 0x42))))
        assertFalse(jpegHasNoPrivateMetadata(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0xFF.toByte(), 0xD9.toByte())))
        val truncated = jpeg().dropLast(1).toByteArray()
        assertFalse(jpegHasNoPrivateMetadata(truncated))
        // 厂商编码器常见的 ICC/Adobe 段允许通过（不含隐私）；其他 APPn 仍拒绝。
        assertTrue(jpegHasNoPrivateMetadata(jpeg(segment(0xE2, "ICC_PROFILE\u0000\u0001\u0001".toByteArray()))))
        assertTrue(jpegHasNoPrivateMetadata(jpeg(segment(0xEE, "Adobe\u0000".toByteArray()))))
        assertFalse(jpegHasNoPrivateMetadata(jpeg(segment(0xE2, "private-vendor-data".toByteArray()))))
        assertFalse(jpegHasNoPrivateMetadata(jpeg(segment(0xE7, "HUAWEI".toByteArray()))))
        // EOI 后补 0 填充（部分厂商编码器行为）不误判。
        assertTrue(jpegHasNoPrivateMetadata(jpeg() + byteArrayOf(0, 0, 0)))
    }

    @Test fun stripJpegMetadataSegmentsRemovesVendorAppSegmentsAndComments() {
        fun segment(marker: Int, payload: ByteArray): ByteArray {
            val len = payload.size + 2
            return byteArrayOf(0xFF.toByte(), marker.toByte(), (len shr 8).toByte(), (len and 0xFF).toByte()) + payload
        }
        fun jpeg(vararg extra: ByteArray): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
            out.write(segment(0xE0, "JFIF\u0000\u0001\u0001".toByteArray()))
            for (s in extra) out.write(s)
            // 编码必需段：量化表 / 帧头 / 哈夫曼表 / 扫描头。脱敏时必须原样保留。
            out.write(segment(0xDB, "DQT".toByteArray()))
            out.write(segment(0xC0, "SOF0".toByteArray()))
            out.write(segment(0xC4, "DHT".toByteArray()))
            out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02))
            out.write(0x12)
            out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
            return out.toByteArray()
        }
        val dirty = jpeg(
            segment(0xE1, "Exif\u0000\u0000GPS".toByteArray()),
            segment(0xE2, "ICC_PROFILE\u0000\u0001\u0001".toByteArray()),
            segment(0xEE, "Adobe\u0000".toByteArray()),
            byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x04, 0x41, 0x42),
        )
        assertFalse(jpegHasNoPrivateMetadata(dirty))
        val clean = stripJpegMetadataSegments(dirty)
        assertTrue(jpegHasNoPrivateMetadata(clean))
        assertTrue(clean.size < dirty.size)
        assertTrue(clean.contentEquals(jpeg()))
        // 去掉全部 APP1–APP15 与 COM，但 DQT/SOF0/DHT 与扫描数据必须逐字节保留。
        val cleanText = String(clean, Charsets.ISO_8859_1)
        assertTrue(cleanText.contains("DQT") && cleanText.contains("SOF0") && cleanText.contains("DHT"))
        assertFalse(cleanText.contains("Exif") || cleanText.contains("ICC_PROFILE") || cleanText.contains("Adobe"))
        assertTrue(cleanText.endsWith("\u0012\u00FF\u00D9"))
    }

    @Test fun oneMiBImageWithMaximumMarksFitsLargeUploadRequestBody() {
        // Base64 前 1 MiB 的 JPEG 编码后长度远低于面板图片长度上限，多猫 marks（最多 8 只）总请求体远小于 7 MiB。
        val dataUrl = encodeUploadDataUrl(ByteArray(MIMI_UPLOAD_MAX_BYTES))
        assertTrue(dataUrl.length < maxImageData)
        assertTrue(dataUrl.length < 1_400_000)
        assertTrue(mimiPanelIsImageData(dataUrl))
        val cats = (0 until 8).map { MimiPanelCat("cat-$it", "猫咪$it", "西区") }
        val body = requireNotNull(mimiPanelUploadBody(
            cats.first(), cats, cats.map { it.id }.toSet(), true, false, "西区", dataUrl, false,
        ))
        assertEquals(7, body.getJSONArray("marks").length())
        val binding = "bind-" + "a".repeat(64)
        val request = MimiNativeHttp.prepare(MimiNativeOperation.Upload, binding, body, MimiNativeProtocol.LegacyV1)
        assertNotNull(request)
        request!!
        assertTrue(request.body.size > MIMI_UPLOAD_MAX_BYTES)
        assertTrue(request.body.size < 7 * 1024 * 1024)
        // 解析回原始字段仍是同一张 1 MiB 图片。
        val parsed = JSONObject(String(request.body, Charsets.UTF_8))
        assertEquals(dataUrl, parsed.getString("image"))
        assertEquals(7, parsed.getJSONArray("marks").length())
    }
}
