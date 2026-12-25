package cn.nynu.campusdemo.feature.map

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowCompat
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import cn.nynu.campusdemo.CampusServiceEntrance
import cn.nynu.campusdemo.CampusWindowTheme
import cn.nynu.campusdemo.ServiceTheme
import cn.nynu.campusdemo.suppressCampusCloseTransition

/**
 * 独立全屏的校园地图页。支持浏览、按地点文字查找及按区域 ID 取景。
 */
class CampusMapActivity : ComponentActivity() {
    companion object {
        const val EXTRA_TARGET = "campus_map_target"
        internal const val EXTRA_ZONE = "campus_map_zone"
        const val MAX_TARGET_LENGTH = 64
    }

    private val vm: CampusMapViewModel by viewModels()

    override fun finish() {
        super.finish()
        suppressCampusCloseTransition()
    }

    override fun finishAfterTransition() {
        super.finishAfterTransition()
        suppressCampusCloseTransition()
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(CampusWindowTheme.themedContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val target = intent?.getStringExtra(EXTRA_TARGET)?.trim()?.take(MAX_TARGET_LENGTH)?.takeIf { it.isNotEmpty() }
        val region = CampusMapRegion.fromZoneId(intent?.getStringExtra(EXTRA_ZONE))
        setContent {
            ServiceTheme {
                val lightBackground = MaterialTheme.colorScheme.background.luminance() > .45f
                CampusWindowTheme.SystemBars(dark = !lightBackground)
                CampusServiceEntrance {
                    Surface(Modifier.fillMaxSize(), color = Color.Transparent) {
                        CampusMapRoute(vm, target, region) { finish() }
                    }
                }
            }
        }
    }
}
