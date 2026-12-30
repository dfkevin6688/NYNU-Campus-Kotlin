package cn.nynu.campusdemo.feature.map

import cn.nynu.campusdemo.core.model.CampusMapRegion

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
import cn.nynu.campusdemo.common.CampusWindowTheme
import cn.nynu.campusdemo.designsystem.ServiceTheme
import cn.nynu.campusdemo.host.suppressCampusCloseTransition

/**
 * 独立全屏的校园地图页。支持浏览、按地点文字查找及按区域 ID 取景。
 */
class CampusMapActivity : ComponentActivity() {
    companion object {
        const val EXTRA_TARGET = "campus_map_target"
        internal const val EXTRA_ZONE = "campus_map_zone"
        const val MAX_TARGET_LENGTH = 64
        /** 选点模式：只显示地图，点击放置标记，确认后以 [RESULT_LAT]/[RESULT_LON] 返回 WGS84 坐标。 */
        const val EXTRA_PICK_LOCATION = "campus_map_pick_location"
        const val EXTRA_PICK_LAT = "campus_map_pick_lat"
        const val EXTRA_PICK_LON = "campus_map_pick_lon"
        const val RESULT_LAT = "campus_map_pick_result_lat"
        const val RESULT_LON = "campus_map_pick_result_lon"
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
        val pickLocation = intent?.getBooleanExtra(EXTRA_PICK_LOCATION, false) == true
        val pickLat = intent?.getDoubleExtra(EXTRA_PICK_LAT, Double.NaN)?.takeIf { it.isFinite() }
        val pickLon = intent?.getDoubleExtra(EXTRA_PICK_LON, Double.NaN)?.takeIf { it.isFinite() }
        setContent {
            ServiceTheme {
                val lightBackground = MaterialTheme.colorScheme.background.luminance() > .45f
                CampusWindowTheme.SystemBars(dark = !lightBackground)
                CampusServiceEntrance {
                    Surface(Modifier.fillMaxSize(), color = Color.Transparent) {
                        CampusMapRoute(
                            vm, target, region, onClose = { finish() },
                            pickLocation = pickLocation, pickLat = pickLat, pickLon = pickLon,
                            onPickConfirm = if (pickLocation) { { lat, lon ->
                                setResult(RESULT_OK, android.content.Intent().putExtra(RESULT_LAT, lat).putExtra(RESULT_LON, lon))
                                finish()
                            } } else null,
                        )
                    }
                }
            }
        }
    }
}
