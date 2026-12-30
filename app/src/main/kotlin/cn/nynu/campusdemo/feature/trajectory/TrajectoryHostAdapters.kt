package cn.nynu.campusdemo.feature.trajectory

import android.app.Activity
import android.widget.FrameLayout
import cn.nynu.campusdemo.feature.learning.LearningVault
import java.io.IOException
import java.util.function.BiConsumer

// The service host passes the existing Activity and school vault separately.
internal class TrajectorySync @Throws(IOException::class) constructor(
    host: Activity, root: FrameLayout, schoolVault: LearningVault?, account: String, completion: BiConsumer<String?, String?>,
) {
    private val reader = TrajectoryReader(host, root, schoolVault, account, completion)
    fun start() = reader.start()
    fun close() = reader.close()
}

/** Compatibility constructor; the real reader receives only a gated, on-demand callback. */
internal class TrajectoryReader @Throws(IOException::class) constructor(
    host: Activity, root: FrameLayout, schoolVault: LearningVault?, account: String,
    completion: BiConsumer<String?, String?>
) : HostTrajectoryPageReader(host, root, { schoolVault?.takeIf { it.status() and 2 != 0 }?.read() }, account, completion)
