package cn.nynu.campusdemo.feature.feedback

import android.content.Context
import android.net.Uri
import cn.nynu.campusdemo.common.UploadCompressionPolicy
import cn.nynu.campusdemo.common.readUploadImageFromUri

/** 反馈图片保持现有 1280px / 240 KiB / 4 轮与失败兜底行为不变。 */
internal val FEEDBACK_UPLOAD_POLICY = UploadCompressionPolicy(
    maxEdge = 1_280,
    maxBytes = 240 * 1024,
    qualities = listOf(70, 64, 58, 52, 46, 40, 34),
    maxPasses = 4,
    lastResortOverLimit = true,
)

internal suspend fun readFeedbackUploadImage(
    context: Context,
    uri: Uri,
    active: () -> Boolean,
): String? = readUploadImageFromUri(context, uri, active, FEEDBACK_UPLOAD_POLICY)
