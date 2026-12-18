package cn.nynu.campusdemo

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal fun localLearningDashboard(
    raw: String?, scope: String, owner: String, verified: Boolean, term: LearningTerm?, day: LocalDate
): JSONObject {
    if (!verified || !validOwner(owner) || scope.isBlank()) return nativeLearningDashboard(null,null)
    val cached = scopedLearningState(raw,scope) ?: return nativeLearningDashboard(null,null)
    val homework = cached.optJSONObject("homework")
    val current = term != null && homework != null && homework.opt("start") == term.start.toString() &&
        homework.optJSONArray("items") != null
    return renderTaskDashboard(nativeLearningDashboard(cached,term.takeIf { current }), day)
        .put("authRequired", cached.optBoolean("authRequired"))
        .put("inboxIssue", cached.optInt("failures") > 0 && cached.optString("inboxTerm") == term?.start?.toString())
}

/** Home, the local to-do page and sync settings all use the canonical scoped cache. */
@Composable
internal fun rememberLocalLearningDashboard(state: CampusState, day: LocalDate): JSONObject {
    val context = LocalContext.current
    val identities = remember(context) { context.identityPrefs() }
    var pending by remember(identities) {
        mutableStateOf(runCatching { identities.getBoolean("pendingLogout",false) }.getOrDefault(true))
    }
    DisposableEffect(identities) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "pendingLogout") pending =
                runCatching { identities.getBoolean("pendingLogout",false) }.getOrDefault(true)
        }
        identities.registerOnSharedPreferenceChangeListener(listener)
        onDispose { identities.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val scope = serviceValue("scope")
    val raw = serviceValue(LEARNING_CACHE)
    val owner = state.session.owner
    val verified = !pending && state.login in setOf(LoginState.SignedIn,LoginState.Expired) &&
        !runCatching { NativeExit.blocked(context) }.getOrDefault(true) && validOwner(owner) && scope.isNotBlank()
    val blank = remember { nativeLearningDashboard(null,null) }
    val opening = remember { nativeLearningDashboard(null,null).put("cacheOpening",true) }
    if (state.login == LoginState.Restoring && !pending) return opening
    if (!verified) return blank
    val term = remember(state.schedule,day) { activeLearningTerm(state.schedule,day) }
    // A different lease immediately uses a blank view, even before its projection finishes.
    val visible = remember(owner,scope,term,day,raw) { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(visible) {
        val projection = withContext(Dispatchers.Default) {
            runCatching { localLearningDashboard(raw,scope,owner,true,term,day) }.getOrNull()
        }
        val current = runCatching {
            val prefs = context.services()
            !NativeExit.blocked(context) && prefs.getString("scope",null) == scope &&
                prefs.getString(LEARNING_CACHE,null).orEmpty() == raw
        }.getOrDefault(false)
        if (current) visible.value = projection ?: blank
    }
    return visible.value ?: if (raw.isEmpty()) blank else opening
}
