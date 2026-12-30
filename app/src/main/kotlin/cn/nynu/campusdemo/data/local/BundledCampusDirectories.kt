package cn.nynu.campusdemo.data.local

import android.content.res.AssetManager
import org.json.JSONObject
import org.json.JSONTokener
import cn.nynu.campusdemo.data.local.BundledCampusDirectories
import cn.nynu.campusdemo.data.local.parseBundledDirectory

/** Bundled data only. The electricity fallback reads only the dorm directory through its protected boot payload. */
internal object BundledCampusDirectories {
    const val CLASSROOM = "classroom-catalog.json"
    const val DORMITORY = "power-dorms.json"

    fun read(assets: AssetManager, name: String): JSONObject {
        require(name == CLASSROOM || name == DORMITORY)
        return assets.open(name).bufferedReader(Charsets.UTF_8).use { parseBundledDirectory(it.readText()) }
    }

    fun powerCompatibilityBoot(seed: String, dormitory: () -> JSONObject): String {
        val data = JSONObject(seed)
        // Only the active electricity fallback consumes a bundled directory.
        runCatching { data.put("dormitoryDirectory", dormitory()) }
        return data.toString()
    }
}

internal fun parseBundledDirectory(text: String): JSONObject {
    require(text.length in 1..128_000)
    val tokenizer = JSONTokener(text)
    val value = tokenizer.nextValue()
    require(value is JSONObject && tokenizer.nextClean() == '\u0000')
    return value
}
