package cn.nynu.campusdemo.feature.hot

internal class FakeHotCacheStore : HotCacheStore {
    val values = HashMap<String, Any?>()
    var failLatestWrite = false
    override fun getString(key: String): String? = values[key] as? String
    override fun getLong(key: String, default: Long): Long = values[key] as? Long ?: default
    override fun writeLatest(raw: String, savedAt: Long, hiddenVersion: String, hiddenIdsJson: String) {
        if (failLatestWrite) throw java.io.IOException("simulated cache write failure")
        values["latest_raw"] = raw
        values["latest_saved_at"] = savedAt
        values["hidden_version"] = hiddenVersion
        values["hidden_ids"] = hiddenIdsJson
        values.remove("history_raw")
        values.remove("history_saved_at")
    }
    override fun writeHidden(hiddenVersion: String, hiddenIdsJson: String) {
        values["hidden_version"] = hiddenVersion
        values["hidden_ids"] = hiddenIdsJson
        values.remove("history_raw")
        values.remove("history_saved_at")
    }
    override fun writeHistory(raw: String, savedAt: Long) {
        values["history_raw"] = raw
        values["history_saved_at"] = savedAt
    }
    override fun clear() = values.clear()
}
