package cn.nynu.campusdemo.feature.timetable

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import cn.nynu.campusdemo.feature.learning.postCorrection

internal data class CorrectionState(
    val busy: Boolean = false,
    val sent: Boolean = false,
    val issue: String = ""
)

internal class CorrectionViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(CorrectionState())
    val state: StateFlow<CorrectionState> = _state.asStateFlow()

    fun submit(term: String, code: String, method: String, name: String = "") {
        val current = _state.value
        if (current.busy || current.sent) return

        _state.value = current.copy(busy = true, issue = "")
        viewModelScope.launch {
            try {
                val ok = postCorrection(getApplication<Application>(), term, code, method, name)
                _state.value = _state.value.copy(
                    busy = false,
                    sent = ok,
                    issue = if (ok) "" else "提交失败"
                )
            } catch (e: CancellationException) {
                _state.value = _state.value.copy(busy = false)
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false,
                    sent = false,
                    issue = "未能确认提交结果，请稍后重试"
                )
            }
        }
    }

    fun reset() {
        if (_state.value.busy) return
        _state.value = CorrectionState()
    }
}
