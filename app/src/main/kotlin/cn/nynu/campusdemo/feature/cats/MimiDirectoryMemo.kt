package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

// Both inputs are immutable snapshots: storage reads/accepted changes replace them. Album and
// per-photo changes use the same pair and never need to rebuild the public directory.
internal class MimiDirectoryMemo {
    private var source: JSONObject? = null
    private var local: JSONObject? = null
    private var rows: List<CatSummary> = emptyList()
    fun get(snapshot: JSONObject, notes: JSONObject, build: () -> List<CatSummary>): List<CatSummary> {
        if (source !== snapshot || local !== notes) {
            rows = build()
            source = snapshot
            local = notes
        }
        return rows
    }
}
