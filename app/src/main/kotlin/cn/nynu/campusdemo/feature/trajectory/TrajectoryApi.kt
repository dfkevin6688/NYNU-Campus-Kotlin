package cn.nynu.campusdemo.feature.trajectory

import android.os.Handler
import android.os.Looper
import java.util.function.BiConsumer
import cn.nynu.campusdemo.core.network.Http

/** Reads the ehall trajectory card over HTTPS using the WebView's session. */
internal class TrajectoryApi private constructor() {
    companion object {
        private const val ENDPOINT =
            "https://ehall.nynu.edu.cn/execCardMethod/8093480480929783/CUS_CARD_ZZFW"
        private const val BODY =
            "{\"cardWid\":\"8093480480929783\",\"cardId\":\"CUS_CARD_ZZFW\",\"method\":\"getChartInfo\"," +
                "\"param\":{\"interfaceName\":\"getXssyGrgj\",\"lang\":\"zh_CN\",\"platformType\":0},\"n\":\"0.1\"}"

        @JvmStatic
        fun fetch(account: String, completion: BiConsumer<String?, Boolean>) {
            Thread({
                val result = try {
                    if (Http.cookiesFor(ENDPOINT).isEmpty()) TrajectoryReply(null)
                    else decodeTrajectoryPayload(
                        Http.postText(ENDPOINT, BODY, mapOf("Accept" to "application/json, text/plain, */*")),
                        account
                    )
                } catch (_: Exception) {
                    TrajectoryReply(null)
                }
                Handler(Looper.getMainLooper()).post {
                    completion.accept(result.rows, result.mismatch)
                }
            }, "ehall-trajectory").start()
        }
    }
}
