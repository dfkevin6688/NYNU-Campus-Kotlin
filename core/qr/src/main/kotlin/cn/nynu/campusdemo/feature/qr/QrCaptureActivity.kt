package cn.nynu.campusdemo.feature.qr

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import cn.nynu.campusdemo.feature.qr.R
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView

/** Portrait, WeChat-style capture screen used by both 喝水 and 洗衣机 QR scanning. */
class QrCaptureActivity : CaptureActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.BLACK
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        findViewById<View>(R.id.qr_scan_back)?.setOnClickListener { finish() }
    }

    override fun initializeContent(): DecoratedBarcodeView {
        setContentView(R.layout.qr_capture)
        return findViewById(R.id.zxing_barcode_scanner)
    }
}
