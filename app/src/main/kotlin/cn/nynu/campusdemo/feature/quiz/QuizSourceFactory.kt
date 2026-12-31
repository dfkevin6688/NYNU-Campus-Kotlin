package cn.nynu.campusdemo.feature.quiz

import android.app.Application
import android.content.pm.ApplicationInfo
import cn.nynu.campusdemo.CampusNetworkContract
import cn.nynu.campusdemo.R
import cn.nynu.campusdemo.feature.quiz.core.QuizManifest
import cn.nynu.campusdemo.feature.quiz.core.QuizPackFormatException
import cn.nynu.campusdemo.feature.quiz.core.QuizQuestion
import cn.nynu.campusdemo.feature.quiz.core.QuizQuestionSource
import java.io.File

/**
 * 题包来源装配：
 * - Debug 且打包了本地离线题包（assets/quiz-bank，-PnynuQuizBankDir 注入）→ 资产来源，供开发离线验证；
 * - 正式发行包永不读取内置题包资产，统一走 HTTPS 分发（NYNU_SERVICE_ORIGIN + v1/quiz 公开接口）；
 * - 两者都没有（未配置服务地址的本地 Debug）→ [QuizMissingSource]，页面显示不可用空态。
 */
internal object QuizSourceFactory {
    fun create(app: Application): QuizQuestionSource {
        if (isDebuggable(app) && assetPackPresent(app)) return QuizAssetSource(app.assets)
        val origin = runCatching {
            CampusNetworkContract.origin(app.getString(R.string.campus_service_origin))
        }.getOrNull()?.toString()?.trimEnd('/')
        if (!origin.isNullOrEmpty()) return QuizHttpSource(origin, File(app.filesDir, CACHE_DIR))
        return QuizMissingSource
    }

    fun isDebuggable(app: Application): Boolean =
        (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun assetPackPresent(app: Application): Boolean = runCatching {
        app.assets.open("${QuizAssetSource.DIR}/manifest.json").use { true }
    }.getOrDefault(false)

    const val CACHE_DIR = "quiz-packs"
}

/** 未配置任何题包来源时的占位实现。 */
internal object QuizMissingSource : QuizQuestionSource {
    override suspend fun manifest(): QuizManifest = throw QuizPackFormatException("quiz source unavailable")
    override suspend fun loadCourse(courseId: String): List<QuizQuestion> =
        throw QuizPackFormatException("quiz source unavailable")
}
