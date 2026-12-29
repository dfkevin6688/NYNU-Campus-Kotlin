package cn.nynu.campusdemo.feature.cats

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cn.nynu.campusdemo.core.request.SubmissionGuard

/**
 * Owns batch-upload submission orchestration for [PanelBatchUpload] so the Composable
 * no longer launches queue IO directly or manages an ad-hoc `submitting` boolean.
 *
 * Semantics:
 * - at most one submission in flight; repeated taps are ignored while busy
 * - the durable [MimiUploadQueueAccess] keeps task ids/idempotency and retries; closing
 *   the page never cancels or re-submits a queue task
 * - callbacks (submitting state + result) are only delivered while the controller is open,
 *   so a disposed page cannot have its state mutated by a late completion
 */
internal class MimiBatchSubmitController(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val guard = SubmissionGuard()
    private val mutableSubmitting = MutableStateFlow(false)
    val submitting = mutableSubmitting.asStateFlow()
    @Volatile private var closed = false

    val isClosed: Boolean get() = closed

    /**
     * Enqueues one batch. Returns false when closed or another submission is in flight.
     * [onResult] runs only if this controller is still open when the queue replies.
     */
    fun submit(
        queue: MimiUploadQueueAccess,
        drafts: List<MimiUploadPhotoDraft>,
        catIds: Set<String>,
        catNames: Map<String, String>,
        unknownCats: Boolean,
        batchArea: MimiUploadArea?,
        positionConsent: Boolean,
        onResult: (MimiUploadEnqueueResult) -> Unit,
    ): Boolean {
        if (closed || !guard.tryStart()) return false
        mutableSubmitting.value = true
        scope.launch {
            val result = withContext(ioDispatcher) {
                val deferred = CompletableDeferred<MimiUploadEnqueueResult>()
                try {
                    queue.enqueue(drafts, catIds, catNames, unknownCats, batchArea, positionConsent) { reply ->
                        deferred.complete(reply)
                    }
                } catch (failure: Exception) {
                    deferred.complete(
                        MimiUploadEnqueueResult.Rejected(
                            failure.message?.take(120)?.takeIf(String::isNotBlank) ?: "无法读取照片队列。",
                        ),
                    )
                }
                deferred.await()
            }
            guard.finish()
            if (closed) return@launch
            mutableSubmitting.value = false
            onResult(result)
        }
        return true
    }

    /** Called when the page is disposed or the queue changes. Does not cancel queue work. */
    fun close() {
        closed = true
        guard.finish()
        mutableSubmitting.value = false
    }
}
