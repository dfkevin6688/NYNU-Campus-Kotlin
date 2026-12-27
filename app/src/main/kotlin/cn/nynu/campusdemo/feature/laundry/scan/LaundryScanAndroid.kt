package cn.nynu.campusdemo.feature.laundry.scan

import android.content.Context
import android.content.SharedPreferences
import cn.nynu.campusdemo.UjingApi
import cn.nynu.campusdemo.feature.laundry.HomeLaundryUsage
import cn.nynu.campusdemo.feature.laundry.UjingSessionRules
import cn.nynu.campusdemo.feature.laundry.UjingVaultSessionBackend
import cn.nynu.campusdemo.feature.laundry.removeLaundryOrder
import org.json.JSONObject

/** 生产会话端口：包装既有 [UjingVaultSessionBackend] 的 vault 修订与订单写入门禁。 */
internal class AndroidLaundryScanSessionPort(context: Context) : LaundryScanSessionPort {
    private val backend = UjingVaultSessionBackend(context.applicationContext)

    override fun revision(): Long = backend.revision()
    override fun current(expected: Long): Boolean = backend.current(expected)
    override fun token(expected: Long): String = backend.token(expected)

    override fun session(): LaundryScanSessionInfo {
        val value = backend.session()
        return LaundryScanSessionInfo(value.orderId, value.orderPending, value.phone)
    }

    override fun writeOrder(
        expected: Long,
        token: String,
        orderId: String?,
        action: (LaundryScanOrderEditor) -> Boolean,
    ): Boolean = backend.writeOrder(expected, token, orderId) { editor ->
        action(AndroidLaundryScanEditor(editor))
    }
}

private class AndroidLaundryScanEditor(private val editor: SharedPreferences.Editor) : LaundryScanOrderEditor {
    override fun putString(key: String, value: String): LaundryScanOrderEditor {
        editor.putString(key, value)
        return this
    }

    override fun putInt(key: String, value: Int): LaundryScanOrderEditor {
        editor.putInt(key, value)
        return this
    }

    override fun putBoolean(key: String, value: Boolean): LaundryScanOrderEditor {
        editor.putBoolean(key, value)
        return this
    }

    override fun remove(key: String): LaundryScanOrderEditor {
        editor.remove(key)
        return this
    }

    override fun removeOrder(): LaundryScanOrderEditor {
        editor.removeLaundryOrder()
        return this
    }

    override fun commit(): Boolean = editor.commit()
}

internal class AndroidLaundryScanPrefsPort(context: Context) : LaundryScanPrefsPort {
    private val prefs = context.applicationContext
        .getSharedPreferences(UjingSessionRules.PREFS, Context.MODE_PRIVATE)

    override fun getString(key: String, def: String): String = prefs.getString(key, def) ?: def

    override fun saveUsage(account: String, orderId: String) {
        HomeLaundryUsage.save(prefs, account, orderId)
    }
}

internal object AndroidLaundryScanApiPort : LaundryScanApiPort {
    override fun scan(token: String, qrCode: String): JSONObject = UjingApi.scan(token, qrCode)
    override fun programs(token: String, deviceId: String): JSONObject = UjingApi.programs(token, deviceId)
    override fun createOrder(token: String, body: JSONObject): JSONObject = UjingApi.createOrder(token, body)
    override fun orderDetail(token: String, orderId: String): JSONObject = UjingApi.orderDetail(token, orderId)
    override fun alipay(token: String, orderId: String, subject: String, deviceId: String): JSONObject =
        UjingApi.alipay(token, orderId, subject, deviceId)
    override fun lastPayStatus(token: String, orderId: String): JSONObject = UjingApi.lastPayStatus(token, orderId)
    override fun succeeded(reply: JSONObject): Boolean = UjingApi.succeeded(reply)
}
