package cn.nynu.campusdemo

import java.io.IOException
import org.json.JSONObject

/** Existing local body size and JSON contract. Does not open a connection or read session state. */
internal object IlifeJsonEnvelope {
    private const val MAX_BODY_CHARACTERS = 200_000

    @JvmStatic
    @Throws(Exception::class)
    fun decode(body: String): JSONObject {
        if (body.length > MAX_BODY_CHARACTERS) throw IOException("too large")
        return JSONObject(body)
    }
}
