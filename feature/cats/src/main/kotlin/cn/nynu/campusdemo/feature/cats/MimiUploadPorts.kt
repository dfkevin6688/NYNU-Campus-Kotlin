package cn.nynu.campusdemo.feature.cats

data class MimiUploadPhotoDraft(
    val imageData: String,
    val capture: MimiUploadCapture,
    val cats: Set<String>? = null,
    val unknownCats: Boolean? = null,
    val area: MimiUploadAreaChoice = MimiUploadAreaChoice(),
)

/** 入队的结构化结果：界面只根据结果类型清空草稿，不解析中文提示。 */
sealed interface MimiUploadEnqueueResult {
    val message: String
    val accepted: Boolean get() = false

    data class Enqueued(val count: Int, val scheduled: Boolean) : MimiUploadEnqueueResult {
        override val accepted: Boolean get() = true
        override val message: String
            get() = if (scheduled) "已加入 $count 张照片，正在上传。"
            else "已加入 $count 张照片，已保存，等待调度上传。"
    }

    data class Rejected(override val message: String) : MimiUploadEnqueueResult
}

interface MimiUploadQueueAccess {
    val items: List<MimiQueuedUpload>
    val idempotencySupported: Boolean
    fun observe(listener: (List<MimiQueuedUpload>) -> Unit): () -> Unit
    fun setIdempotencyCapability(supported: Boolean)
    fun enqueue(
        drafts: List<MimiUploadPhotoDraft>, catIds: Set<String>, catNames: Map<String, String>, unknownCats: Boolean,
        batchArea: MimiUploadArea?, positionConsent: Boolean, returnResult: (MimiUploadEnqueueResult) -> Unit,
    )
    fun cancel(id: String)
    fun retry(id: String)
    fun acknowledge(id: String)
    fun close()
    suspend fun followReceipts(active: () -> Boolean, deliver: (MimiPanelReceipt) -> Unit)
}
