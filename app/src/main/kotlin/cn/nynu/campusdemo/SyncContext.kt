package cn.nynu.campusdemo

import cn.nynu.campusdemo.host.VerificationPanel

import cn.nynu.campusdemo.host.AccountSyncTimers

import android.app.Activity
import android.net.Uri
import android.os.Handler
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.FrameLayout
import java.util.function.BooleanSupplier
import org.json.JSONObject
import cn.nynu.campusdemo.feature.learning.LEARNING_IDENTITY_LEASE
import cn.nynu.campusdemo.feature.learning.LEARNING_PRINCIPAL
import cn.nynu.campusdemo.host.WebViewSyncBase
import cn.nynu.campusdemo.feature.learning.learningSavedOwnerAllowed

/**
 * Shared configuration and runtime facilities for the one active [SyncFlow].
 * It owns the credential/remember state and performs the shared WebView actions; the coordinator
 * owns the WebView, generation counter and the single active flow reference.
 */
internal class SyncContext(
    val host: Activity,
    val root: FrameLayout,
    val events: AccountSync.Host,
    val kind: String,
    val loginStarted: Long,
    scope: String?,
    initialAccount: String,
    initialPassword: String,
    remember: Boolean,
    val manualSaved: Boolean,
    val nativeSchedule: Boolean,
    requestedPowerRequestId: String,
    val callbacks: Handler,
    private val webNow: () -> WebView?,
    private val generationNow: () -> Int,
    private val bumpGeneration: () -> Unit,
    private val pollAction: () -> Unit,
    private val closeSync: () -> Unit,
    private val flowNow: () -> SyncFlow?
) {
    val power = kind == "power"
    val school = !power && kind != "chaoxing" && kind != "learning-cookie"
    val grades = kind == "grades"
    val curriculum = kind == "curriculum"
    val classroomQuery = if (kind == "classroom") JSONObject(requireNotNull(scope)).also {
        require(it.optString("op") == "search")
    } else null
    val sessionOnly = kind.endsWith("-cookie")
    val requestedAccount = if (school || power) initialAccount else ""
    var account = initialAccount
    var password = initialPassword
    val canUseSaved = !power && password.isEmpty() &&
        if (school) requestedAccount.isNotEmpty() && (events.schoolVault().status() and 2) != 0
        else manualSaved || (events.learningVault().status() and 2) != 0
    val explicitCredentials = (kind == "chaoxing" || kind == "account") &&
        !manualSaved && account.isNotEmpty() && password.isNotEmpty()
    var rememberAccount: String? = initialAccount.takeIf { explicitCredentials && remember }
    var rememberPassword: String? = initialPassword.takeIf { explicitCredentials && remember }
    var rememberResult: Boolean? = if (explicitCredentials && remember) false else null
    var rememberedSubmitted = false
    var loadedSaved = false
    var campusEntry = false
    var lastLoggedUrl = ""
    val powerRequestId = if (power) requestedPowerRequestId else ""
    val userAgent = if (power) POWER_UA else DESKTOP_UA

    val verification = VerificationPanel(host, root, events, loginStarted) { cancelVerification() }
    val timers = AccountSyncTimers(callbacks, loginStarted, SystemClock::elapsedRealtime,
        Runnable { pollAction() }, BooleanSupplier { expired() }, Runnable { verification.tick() })
    val submit = asset("account-submit.js")

    val web: WebView? get() = webNow()
    val generation: Int get() = generationNow()

    fun advanceGeneration() {
        bumpGeneration()
    }

    fun asset(name: String): String = WebViewSyncBase.readAsset(host, name)

    fun debug(message: String) = AccountSync.debug(message)

    fun powerLog(text: String) {
        if (AccountSync.legacyPowerDiagnosticsEnabled(power, { AccountSync.debugLogging }, { events.legacyPowerDiagnosticMode() })) {
            android.util.Log.d("NYNU-POWER", text)
        }
    }

    fun allowed(u: Uri): Boolean {
        val h = u.host
        if (school && campusEntry && h == SCHOOL_CAMPUS_HOST) {
            return u.userInfo == null && u.path?.startsWith(SCHOOL_CAMPUS_PATH_PREFIX) == true &&
                ((u.scheme == "http" && (u.port == -1 || u.port == 80)) ||
                 (u.scheme == "https" && (u.port == -1 || u.port == 443)))
        }
        return u.scheme == "https" && h != null && u.userInfo == null && (u.port == -1 || u.port == 443) &&
            when {
                power -> h == POWER_HOST || h == SCHOOL_AUTH_HOST
                school -> h == SCHOOL_PORTAL_HOST || h == SCHOOL_AUTH_HOST
                else -> h.endsWith(LEARNING_ROOT_SUFFIX)
            }
    }

    fun armWatchdog() = timers.arm()

    fun schedule() = schedule(timers.pollDelay())

    fun schedule(delay: Long) {
        if (webNow() == null) return
        timers.schedule(delay)
    }

    fun expired(): Boolean {
        val browser = webNow() ?: return true
        val due = timers.nextDeadline()
        if (due == 0L || SystemClock.elapsedRealtime() < due) return false
        val flow = flowNow() ?: return false
        return flow.onExpired(browser, due)
    }

    fun readBlocked(): Boolean = flowNow()?.readBlocked() == true

    fun isVerifying(): Boolean = verification.isVerifying()

    fun hideVerification() {
        if (!verification.isVerifying()) return
        val browser = webNow() ?: return
        verification.hide(browser)
    }

    fun cancelVerification(): Boolean {
        if (!verification.isVerifying()) return false
        finish(null, "已取消学习通验证", true)
        return true
    }

    fun completeCredentialSignIn(verifiedAccount: String?) {
        val vault = if (school) events.schoolVault() else events.learningVault()
        debug("credential sign-in school=$school manual=$manualSaved explicit=$explicitCredentials submitted=$rememberedSubmitted")
        if (manualSaved) vault.setAuto(true)
        else if (explicitCredentials && rememberedSubmitted) {
            val savedSecret = rememberPassword
            val savedOwner = rememberAccount
            if (savedSecret != null && savedOwner != null && (!school || savedOwner.equals(verifiedAccount, ignoreCase = true))) {
                rememberResult = vault.save(savedOwner, savedSecret)
                if (rememberResult == false) vault.setAuto(false)
                debug("credential save=$rememberResult")
            } else if (savedSecret == null) {
                vault.forget()
            }
        }
        rememberAccount = null
        rememberPassword = null
        CookieManager.getInstance().flush()
    }

    fun loadSaved(): Boolean {
        val vault = if (school) events.schoolVault() else events.learningVault()
        if (!canUseSaved || loadedSaved || (!manualSaved && (vault.status() and 2) == 0)) return false
        loadedSaved = true
        val pair = vault.read() ?: return false
        try {
            val owner = pair.getOrNull(0) ?: return false
            if (school) {
                if (!requestedAccount.equals(owner, ignoreCase = true)) return false
            } else if (!power) {
                // Automatic learning renewal must prove the saved credential belongs to the current
                // confirmed learning principal under the current service scope. Explicit form input
                // never reaches loadSaved (password is non-empty there), so it stays unaffected.
                val prefs = host.services()
                if (!learningSavedOwnerAllowed(
                        prefs.getString("scope", null),
                        prefs.getString(LEARNING_PRINCIPAL, null),
                        prefs.getString(LEARNING_IDENTITY_LEASE, null),
                        owner
                    )
                ) return false
            }
            val saved = pair.getOrNull(1) ?: return false
            account = owner
            password = saved
            return true
        } finally {
            java.util.Arrays.fill(pair, null)
        }
    }

    fun finish(data: JSONObject?, issue: String?, auth: Boolean) {
        if (webNow() == null) return
        var result = data
        var problem = issue
        debug("finish " + (if (problem.isNullOrEmpty()) "ok" else "failed") +
            " auth=$auth bytes=" + (result?.toString()?.length ?: 0))
        powerLog("finish " + problem.orEmpty().ifEmpty { "ok" })
        if (result != null && rememberResult != null) {
            try { result.put("remembered", rememberResult) } catch (_: Exception) { }
        }
        val flow = flowNow()
        val readingHomework = flow?.isReadingHomework() == true
        val submitted = flow?.submittedForFinish() ?: 0L
        if (!school && result == null && loadedSaved && auth && submitted > 0L && !readingHomework)
            events.learningVault().setAuto(false)
        if ((result?.toString()?.toByteArray(Charsets.UTF_8)?.size ?: 0) > 200_000) {
            problem = "返回的数据过大"
            result = null
        }
        if (result != null || power || (!school && readingHomework && !auth)) CookieManager.getInstance().flush()
        closeSync()
        if (power) events.powerComplete(powerRequestId, result, problem)
        else events.syncComplete(result, problem, auth)
    }

    fun releaseCredentials() {
        account = ""
        password = ""
        rememberAccount = null
        rememberPassword = null
    }

    companion object {
        const val LOGIN_LIMIT: Long = 45_000
        const val POWER_ENTRY = "https://dk.nynu.edu.cn/outIndex/power"
        const val POWER_HOST = "dk.nynu.edu.cn"
        const val SCHOOL_AUTH_HOST = "authserver.nynu.edu.cn"
        const val SCHOOL_PORTAL_HOST = "vpn.nynu.edu.cn"
        const val SCHOOL_CAMPUS_HOST = "nysyjw.nynu.edu.cn"
        const val SCHOOL_CAMPUS_PATH_PREFIX = "/nysfjw/"
        const val SCHOOL_LOGIN = "https://authserver.nynu.edu.cn/authserver/login"
        const val LEARNING_ROOT_SUFFIX = ".chaoxing.com"
        const val POWER_UA = "Mozilla/5.0 (Linux; Android 13; Pixel 6) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 " +
            "MicroMessenger/8.0.44(0x18002c2b) NetType/WIFI Language/zh_CN"
        const val DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
