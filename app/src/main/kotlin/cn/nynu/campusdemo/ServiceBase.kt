package cn.nynu.campusdemo

import android.content.Context
import androidx.activity.ComponentActivity
import cn.nynu.campusdemo.common.CampusWindowTheme

/** Kotlin base for the native host activities (was the 2-line Java ServiceBase placeholder). */
internal abstract class ServiceBase : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(CampusWindowTheme.themedContext(newBase))
    }
}
