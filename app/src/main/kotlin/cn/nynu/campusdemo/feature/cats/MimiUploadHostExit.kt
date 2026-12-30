package cn.nynu.campusdemo.feature.cats

/** 退出清理：等待本地提交区排空、使旧写者失效后执行可验证的逐项清理。 */
internal fun clearMimiUploadStateExclusive(
    gate: MimiUploadQueueGate,
    io: MimiUploadCleanupIo,
): MimiUploadCleanupResult = gate.exclusiveExit { clearMimiUploadState(io) }
