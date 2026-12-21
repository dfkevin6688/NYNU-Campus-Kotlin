package cn.nynu.campusdemo.feature.laundry

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import cn.nynu.campusdemo.CampusServiceMessages
import cn.nynu.campusdemo.LearningVault
import cn.nynu.campusdemo.UjingApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Native U净 SMS login (phone + code), replacing the old page's login form.
 * Same calls as the old host: `UjingApi.sendCaptcha(phone)` / `UjingApi.login(phone, code)`; the
 * returned token is saved in `LearningVault("ujing")` and `serviceSubjectId` in prefs `ujing`
 * (same keys the old page/host used), then the slice refreshes its session from the vault.
 */
@Composable
internal fun UjingLoginPanel(onClose: () -> Unit, onLoggedIn: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    fun issueOf(reply: JSONObject): String {
        val codeValue = reply.optInt("code", -999)
        val msg = reply.optString("msg")
        return CampusServiceMessages.laundry(codeValue, msg).ifBlank { msg.ifBlank { "请求失败，请稍后重试" } }
    }

    Dialog(onDismissRequest = { if (!busy) onClose() }) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp,
            modifier = Modifier.widthIn(max = 560.dp),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("登录 U净", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton({ if (!busy) onClose() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("关闭") }
                }
                Text(
                    "使用 U净绑定的手机号和短信验证码登录；凭证只保存在本机。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it.filter(Char::isDigit).take(11) },
                    label = { Text("手机号") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.filter(Char::isDigit).take(8) },
                        label = { Text("短信验证码") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = {
                            val target = phone.trim()
                            if (!target.matches(Regex("\\d{11}"))) { error = "请输入 11 位手机号"; return@OutlinedButton }
                            error = ""
                            busy = true
                            message = "正在发送短信…"
                            scope.launch {
                                val reply = withContext(Dispatchers.IO) { runCatching { UjingApi.sendCaptcha(target) }.getOrNull() }
                                busy = false
                                if (reply == null) {
                                    error = "网络异常，请稍后重试"
                                    message = ""
                                } else if (UjingApi.succeeded(reply)) {
                                    sent = true
                                    message = "短信已发送，请填写验证码"
                                } else {
                                    error = issueOf(reply)
                                    message = ""
                                }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("发送验证码") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                if (message.isNotEmpty() && !busy) Text(message, style = MaterialTheme.typography.bodyMedium)
                Button(
                    onClick = {
                        val target = phone.trim()
                        val sms = code.trim()
                        if (!target.matches(Regex("\\d{11}"))) { error = "请输入 11 位手机号"; return@Button }
                        if (!sent) { error = "请先发送短信验证码"; return@Button }
                        if (!sms.matches(Regex("\\d{4,8}"))) { error = "请输入短信验证码"; return@Button }
                        error = ""
                        busy = true
                        message = "正在登录…"
                        scope.launch {
                            val reply = withContext(Dispatchers.IO) { runCatching { UjingApi.login(target, sms) }.getOrNull() }
                            if (reply == null) {
                                busy = false
                                error = "网络异常，请稍后重试"
                                message = ""
                                return@launch
                            }
                            if (!UjingApi.succeeded(reply)) {
                                busy = false
                                error = issueOf(reply)
                                message = ""
                                return@launch
                            }
                            val account = reply.optJSONObject("data")
                            val token = account?.optString("token").orEmpty()
                            val subject = account?.optString("serviceSubjectId").orEmpty()
                            if (token.isEmpty()) {
                                busy = false
                                error = "登录没有返回凭证，请重试"
                                message = ""
                                return@launch
                            }
                            runCatching {
                                LearningVault(app, "ujing").save(target, token)
                                app.getSharedPreferences(UjingSessionRules.PREFS, Context.MODE_PRIVATE)
                                    .edit().putString("serviceSubjectId", subject).apply()
                            }.onFailure {
                                busy = false
                                error = "登录凭证未能保存，请重试"
                                message = ""
                                return@launch
                            }
                            busy = false
                            onLoggedIn()
                            onClose()
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) { Text("登录") }
            }
        }
    }
}
