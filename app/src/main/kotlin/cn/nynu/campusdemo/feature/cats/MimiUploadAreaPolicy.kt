package cn.nynu.campusdemo.feature.cats

import java.util.UUID
import org.json.JSONObject

/**
 * 是否允许把精确坐标（经纬度/精度/来源/同意标记）写入投稿。
 * 保留原有发图流程：自动判断区域模式沿用旧行为；手动选择区域或“不填写”时一律不附带坐标。
 */
internal fun mimiUploadIncludeExactLocation(areaMode: String, hasCoordinates: Boolean): Boolean =
    hasCoordinates && areaMode == "auto"

internal enum class MimiUploadArea(val code: String, val label: String) {
    East("east", "东区"), Central("central", "中区"), West("west", "西区");

    companion object {
        fun fromCode(code: String?) = entries.firstOrNull { it.code == code }
    }
}

/** Per-photo override. [overridesBatch] distinguishes "inherit" from an explicit "clear to null". */
internal data class MimiUploadAreaChoice(
    val overridesBatch: Boolean = false,
    val area: MimiUploadArea? = null,
) {
    fun effective(batchArea: MimiUploadArea?) = if (overridesBatch) area else batchArea
}

internal data class MimiUploadAreaEvidence(
    val gps: MimiUploadGps?,
    val suggested: MimiUploadArea?,
)

/** A null classifier result means unknown; the UI must let the user pick the area manually. */
internal typealias MimiUploadAreaClassifier = (MimiUploadGps) -> MimiUploadArea?

/** 相机 EXIF 常缺 GPSHPositioningError；缺精度时按上限 50 米保守估算，仍要求离边界留足余量。 */
internal const val MIMI_EXIF_MISSING_ACCURACY_METERS = 50.0

internal val mimiDefaultUploadAreaClassifier: MimiUploadAreaClassifier = { gps ->
    // Temporary project rule from 03: only a clear point inside one of the three tentative
    // campus thirds yields a suggestion; boundary/outside/uncertain cases are null.
    // 照片 EXIF 可能没有 GPSHPositioningError：按 50 米保守值参与判断，离边界不足时仍回退手动/地图选点。
    val accuracy = gps.accuracyMeters ?: MIMI_EXIF_MISSING_ACCURACY_METERS
    mimiSuggestedArea(gps.latitude, gps.longitude, accuracy)
        ?.let { area -> MimiUploadArea.fromCode(area.wire) }
}

internal fun mimiUploadSuggestArea(
    gps: MimiUploadGps?, classifier: MimiUploadAreaClassifier = mimiDefaultUploadAreaClassifier,
): MimiUploadArea? = gps?.let(classifier)

internal data class MimiUploadAreaAdvice(
    val suggested: MimiUploadArea?,
    val needsReview: Boolean,
    val exceptions: List<Int>,
)

internal fun mimiUploadAreaAdvice(results: List<MimiUploadArea?>): MimiUploadAreaAdvice {
    if (results.isEmpty()) return MimiUploadAreaAdvice(null, false, emptyList())
    val known = results.filterNotNull().distinct()
    val certain = results.none { it == null } && known.size == 1
    return MimiUploadAreaAdvice(
        suggested = if (certain) known.single() else null,
        needsReview = !certain,
        exceptions = when {
            certain || results.isEmpty() -> emptyList()
            known.size > 1 -> results.indices.filter { results[it] != results.firstOrNull() }
            else -> results.indices.filter { results[it] == null }
        },
    )
}

internal fun mimiUploadBatchAdvice(photos: List<MimiUploadAreaEvidence>): MimiUploadAreaAdvice =
    mimiUploadAreaAdvice(photos.filter { it.gps != null }.map { it.suggested })

/** Suggestion is never persisted as a server read; it can only become this photo's explicit area. */
internal fun mimiApprovedUploadArea(
    gps: MimiUploadGps?, classifier: MimiUploadAreaClassifier = mimiDefaultUploadAreaClassifier,
): MimiUploadArea? = mimiUploadSuggestArea(gps, classifier)

internal fun mimiUploadSighting(
    batchArea: MimiUploadArea?, photoArea: MimiUploadAreaChoice, capture: MimiUploadCapture, positionConsent: Boolean,
): JSONObject = JSONObject().apply {
    put("batch_area", batchArea?.code ?: JSONObject.NULL)
    if (photoArea.overridesBatch) put("area", photoArea.area?.code ?: JSONObject.NULL)
    capture.capturedAt?.let { put("captured_at", it) }
    capture.gps?.takeIf { positionConsent }?.let {
        put("latitude", it.latitude)
        put("longitude", it.longitude)
        it.accuracyMeters?.let { accuracy -> put("accuracy_m", accuracy) }
        put("location_source", capture.locationSource.wire)
        put("location_consent", true)
    }
}

/** Builds one independent queued item per selected photo; no photo inherits another photo's capture. */
internal fun mimiUploadQueuedUploads(
    drafts: List<MimiUploadPhotoDraft>,
    catIds: Set<String>,
    catNames: Map<String, String>,
    unknownCats: Boolean,
    batchArea: MimiUploadArea?,
    positionConsent: Boolean,
    origin: String,
    batchId: String = UUID.randomUUID().toString(),
    now: Long = System.currentTimeMillis(),
    newKey: () -> String = ::mimiUploadNewKey,
): List<MimiQueuedUpload> = drafts.mapIndexed { index, draft ->
    val photoCats = draft.cats ?: catIds
    val primary = photoCats.first()
    MimiQueuedUpload(
        id = newKey(),
        catId = primary,
        catName = catNames[primary].orEmpty(),
        marks = photoCats.drop(1),
        unknownCats = draft.unknownCats ?: unknownCats,
        sighting = mimiUploadSighting(batchArea, draft.area, draft.capture, positionConsent),
        createdAt = now,
        runAt = now,
        origin = origin,
        batchId = batchId,
        batchIndex = index + 1,
        batchSize = drafts.size,
    )
}
