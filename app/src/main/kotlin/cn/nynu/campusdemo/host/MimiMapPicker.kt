package cn.nynu.campusdemo.host

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import cn.nynu.campusdemo.feature.map.CampusMapActivity

@Composable
internal fun rememberMimiMapPicker(onPicked: (Double, Double) -> Unit): (Pair<Double, Double>?) -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val lat = result.data?.getDoubleExtra(CampusMapActivity.RESULT_LAT, Double.NaN)
            val lon = result.data?.getDoubleExtra(CampusMapActivity.RESULT_LON, Double.NaN)
            if (lat != null && lon != null && lat.isFinite() && lon.isFinite()) onPicked(lat, lon)
        }
    }
    return { initial ->
        val intent = Intent(context, CampusMapActivity::class.java)
            .putExtra(CampusMapActivity.EXTRA_PICK_LOCATION, true)
        if (initial != null) {
            intent.putExtra(CampusMapActivity.EXTRA_PICK_LAT, initial.first)
            intent.putExtra(CampusMapActivity.EXTRA_PICK_LON, initial.second)
        }
        runCatching { launcher.launch(intent) }
        Unit
    }
}
