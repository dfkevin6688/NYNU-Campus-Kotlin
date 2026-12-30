package cn.nynu.campusdemo.feature.qr

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 用虚拟 ActivityResultRegistry 驱动真实 rememberQrScanLauncher：权限拒绝、取消、空结果、启动失败与正常扫码。
 * 不启动相机、不读取真实设备状态。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QrScannerTest {
    @get:Rule
    val compose = createComposeRule()

    private class Launch(val requestCode: Int, val contract: ActivityResultContract<*, *>, val input: Any?)

    private class FakeRegistry : ActivityResultRegistry() {
        val launches = mutableListOf<Launch>()
        var failOnLaunch: (ActivityResultContract<*, *>) -> Boolean = { false }

        override fun <I : Any?, O : Any?> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            if (failOnLaunch(contract)) throw IllegalStateException("synthetic launch failure")
            launches += Launch(requestCode, contract, input)
        }
    }

    private class CameraContext(base: Context, private val granted: Boolean) : ContextWrapper(base) {
        override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
            if (granted && permission == Manifest.permission.CAMERA) PackageManager.PERMISSION_GRANTED
            else PackageManager.PERMISSION_DENIED
    }

    private val events = mutableListOf<String>()
    private val scans = mutableListOf<String>()
    private val messages = mutableListOf<String>()
    private lateinit var registry: FakeRegistry
    private var launch: () -> Unit = {}

    private fun mount(cameraGranted: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        registry = FakeRegistry()
        compose.setContent {
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = registry
            }
            CompositionLocalProvider(
                LocalContext provides CameraContext(app, cameraGranted),
                LocalActivityResultRegistryOwner provides owner,
            ) {
                launch = rememberQrScanLauncher(
                    onScan = { scans += it },
                    onMessage = { messages += it },
                    onStart = { events += "start" },
                    onEnd = { events += "end" },
                )
            }
        }
        compose.waitForIdle()
    }

    private fun launchScan() {
        compose.runOnIdle { launch() }
        compose.waitForIdle()
    }

    private fun dispatchScan(resultCode: Int, contents: String?) {
        val request = registry.launches.last { it.contract is ScanContract }
        compose.runOnIdle {
            val data = contents?.let { Intent().putExtra("SCAN_RESULT", it) }
            assertTrue(registry.dispatchResult(request.requestCode, resultCode, data))
        }
        compose.waitForIdle()
    }

    @Test
    fun grantedCameraLaunchesQrCaptureAndDeliversTrimmedResultAfterEnd() {
        mount(cameraGranted = true)
        launchScan()
        assertEquals(listOf("start"), events)
        assertEquals(1, registry.launches.size)
        assertTrue(registry.launches[0].contract is ScanContract)
        val options = registry.launches[0].input as ScanOptions
        assertEquals(QrCaptureActivity::class.java, options.captureActivity)
        assertEquals("", options.moreExtras["PROMPT_MESSAGE"])
        assertEquals(false, options.moreExtras["BEEP_ENABLED"])

        dispatchScan(Activity.RESULT_OK, "  https://i.hnkzy.com/q/1/861089059523416  ")
        assertEquals(listOf("start", "end"), events)
        assertEquals(listOf("https://i.hnkzy.com/q/1/861089059523416"), scans)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun permissionRequestGrantedThenLaunchesScannerAndDeliversResult() {
        mount(cameraGranted = false)
        launchScan()
        assertEquals(listOf("start"), events)
        assertEquals(1, registry.launches.size)
        val request = registry.launches[0]
        assertTrue(request.contract is ActivityResultContracts.RequestPermission)
        assertEquals(Manifest.permission.CAMERA, request.input)

        compose.runOnIdle { assertTrue(registry.dispatchResult(request.requestCode, true)) }
        compose.waitForIdle()
        assertEquals(listOf("start"), events)
        assertEquals(2, registry.launches.size)
        assertTrue(registry.launches[1].contract is ScanContract)
        assertTrue(scans.isEmpty())
        assertTrue(messages.isEmpty())

        dispatchScan(Activity.RESULT_OK, "qr-payload")
        assertEquals(listOf("start", "end"), events)
        assertEquals(listOf("qr-payload"), scans)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun permissionDeniedEndsAndShowsMessageWithoutScanning() {
        mount(cameraGranted = false)
        launchScan()
        val request = registry.launches.single()
        compose.runOnIdle { assertTrue(registry.dispatchResult(request.requestCode, false)) }
        compose.waitForIdle()

        assertEquals(listOf("start", "end"), events)
        assertEquals(listOf("需要相机权限才能扫码，请在系统设置中允许相机权限"), messages)
        assertTrue(scans.isEmpty())
        assertEquals(1, registry.launches.size)
        assertFalse(registry.launches.any { it.contract is ScanContract })
    }

    @Test
    fun cancelledScanEndsWithoutScanOrMessage() {
        mount(cameraGranted = true)
        launchScan()
        dispatchScan(Activity.RESULT_CANCELED, null)

        assertEquals(listOf("start", "end"), events)
        assertTrue(scans.isEmpty())
        assertTrue(messages.isEmpty())
    }

    @Test
    fun blankScanResultIsTreatedAsCancel() {
        mount(cameraGranted = true)
        launchScan()
        dispatchScan(Activity.RESULT_OK, "   ")

        assertEquals(listOf("start", "end"), events)
        assertTrue(scans.isEmpty())
        assertTrue(messages.isEmpty())
    }

    @Test
    fun launchFailureEndsAndShowsMessage() {
        mount(cameraGranted = true)
        registry.failOnLaunch = { it is ScanContract }
        launchScan()

        assertEquals(listOf("start", "end"), events)
        assertEquals(listOf("没有可用的扫码界面"), messages)
        assertTrue(scans.isEmpty())
    }
}
