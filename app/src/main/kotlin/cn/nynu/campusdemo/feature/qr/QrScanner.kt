package cn.nynu.campusdemo.feature.qr

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/**
 * Standard camera-permission flow + continuous in-app QR scanning (ZXing embedded).
 * Call [onStart] before leaving the page and [onEnd] when the scanner result returns so callers
 * can suppress their own ON_RESUME refresh while a scan is in flight.
 */
@Composable
internal fun rememberQrScanLauncher(
    onScan: (String) -> Unit,
    onMessage: (String) -> Unit,
    onStart: () -> Unit = {},
    onEnd: () -> Unit = {},
): () -> Unit {
    val context = LocalContext.current
    val latestScan by rememberUpdatedState(onScan)
    val latestMessage by rememberUpdatedState(onMessage)
    val latestStart by rememberUpdatedState(onStart)
    val latestEnd by rememberUpdatedState(onEnd)
    val options = remember {
        ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("")
            .setBeepEnabled(false)
            .setOrientationLocked(true)
            .setBarcodeImageEnabled(false)
            .setCaptureActivity(QrCaptureActivity::class.java)
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        latestEnd()
        val contents = result.contents?.trim().orEmpty()
        if (contents.isNotEmpty()) latestScan(contents)
    }
    fun launchScanner() {
        runCatching { scanner.launch(options) }.onFailure {
            latestEnd()
            latestMessage("没有可用的扫码界面")
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchScanner()
        else {
            latestEnd()
            latestMessage("需要相机权限才能扫码，请在系统设置中允许相机权限")
        }
    }
    return {
        latestStart()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchScanner()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }
}
