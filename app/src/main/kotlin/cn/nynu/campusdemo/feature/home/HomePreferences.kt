package cn.nynu.campusdemo.feature.home

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.campusPrefs

internal class HomePreferences(private val context: Context) {
    private val sceneKey = stringPreferencesKey("home_scene")
    private val layoutKey = stringPreferencesKey("home_layout")
    private val randomKey = booleanPreferencesKey("home_random_scene")

    private fun decode(pref: Preferences): Desktop =
        Desktop(Scene.restore(pref[sceneKey]), HomeLayout.decode(pref[layoutKey]))

    val desktop = context.campusPrefs.data.map(::decode)
        .catch { if (it is IOException) emit(Desktop()) else throw it }

    /** 是否开启「每次打开随机首页背景」。 */
    val randomEnabled = context.campusPrefs.data.map { it[randomKey] ?: false }
        .catch { if (it is IOException) emit(false) else throw it }

    /** Startup read of the same DataStore that already supplies [ScheduleStore.isWeekly]. */
    suspend fun load(): Desktop = try {
        val pref = context.campusPrefs.data.first()
        val saved = decode(pref)
        if (pref[randomKey] == true) {
            // 每次启动 App 换一张新的随机校园风景，并写回当前背景，首页/编辑器/关闭后保持一致。
            val next = saved.copy(scene = HomeLayout.randomScene(saved.scene))
            runCatching { context.campusPrefs.edit { it[sceneKey] = next.scene.name } }
            next
        } else saved
    } catch (e: IOException) {
        Desktop()
    }

    suspend fun save(value: Desktop) {
        context.campusPrefs.edit {
            it[sceneKey] = value.scene.name
            it[layoutKey] = HomeLayout.encode(value.items)
        }
    }

    /** 开启时立即换一张随机背景；关闭后保留当前这张，可在首页自定义里重新选择。 */
    suspend fun setRandomScene(enabled: Boolean) {
        context.campusPrefs.edit { pref ->
            pref[randomKey] = enabled
            if (enabled) pref[sceneKey] = HomeLayout.randomScene(Scene.restore(pref[sceneKey])).name
        }
    }
}

internal val Tile.path: String get() = when (this) {
    Tile.Agenda -> Glyph.grid
    Tile.Power -> Glyph.bolt
    Tile.Laundry -> Glyph.washer
    Tile.Water -> Glyph.drop
    Tile.Grades -> Glyph.chart
    Tile.Cats -> Glyph.cats
    Tile.More -> Glyph.more
    Tile.Tasks -> Glyph.tasks
    Tile.Library -> Glyph.book
    Tile.Climate -> Glyph.more
    Tile.Dryer -> Glyph.bolt
}
