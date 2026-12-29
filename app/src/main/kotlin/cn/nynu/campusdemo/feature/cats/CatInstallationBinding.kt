package cn.nynu.campusdemo.feature.cats

import android.content.Context
import android.provider.Settings
import java.security.MessageDigest
import java.util.Locale

/** Shared first-party compatibility value; the existing page still owns registration and cache. */
internal object CatInstallationBinding {
    @JvmStatic
    fun from(context: Context): String = derive(
        readAndroidId = { Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) },
        readPackageName = { context.packageName },
    )

    internal fun derive(readAndroidId: () -> String?, readPackageName: () -> String): String {
        return try {
            val androidId = readAndroidId()
            if (androidId == null || androidId.length < 4) return ""
            val source = "nynu-cat-bind-v1|" + readPackageName() + "|" + androidId
            val hashed = MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
            val binding = StringBuilder("bind-")
            for (value in hashed) binding.append(String.format(Locale.ROOT, "%02x", value))
            binding.toString()
        } catch (_: Exception) {
            ""
        }
    }
}
