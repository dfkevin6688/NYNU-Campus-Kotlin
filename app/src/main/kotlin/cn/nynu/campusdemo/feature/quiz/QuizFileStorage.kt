package cn.nynu.campusdemo.feature.quiz

import android.content.Context
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.common.identityPrefs
import cn.nynu.campusdemo.feature.quiz.core.QuizStorage
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 按账号 owner 隔离的题包学习状态文件（filesDir/quiz/state_<ownerHash>.json）。
 * 只在 IO 线程读写，先写临时文件再原子替换；退出登录门禁（pendingLogout / ExitFence）期间拒绝写入。
 */
internal class QuizFileStorage(private val app: Context, owner: String) : QuizStorage {
    private val target = File(File(app.filesDir, "quiz"), "state_${ownerTag(owner)}.json")

    override suspend fun read(): String? = withContext(Dispatchers.IO) {
        if (!target.isFile) return@withContext null
        runCatching { target.readText(Charsets.UTF_8) }.getOrNull()
    }

    override suspend fun write(payload: String): Boolean = withContext(Dispatchers.IO) {
        if (NativeExit.blocked(app) || app.identityPrefs().getBoolean("pendingLogout", false)) return@withContext false
        runCatching {
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.writeText(payload, Charsets.UTF_8)
            try {
                Files.move(temp.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            true
        }.getOrDefault(false)
    }

    companion object {
        /** 账号标识的稳定摘要；空 owner（游客）单独一个作用域。 */
        fun ownerTag(owner: String): String {
            if (owner.isEmpty()) return "guest"
            val digest = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(16)
        }
    }
}
