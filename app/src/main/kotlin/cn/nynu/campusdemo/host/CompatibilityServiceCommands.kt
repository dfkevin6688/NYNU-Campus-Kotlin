package cn.nynu.campusdemo

/** Only operations still invoked by the bundled non-Mimi web shell. */
internal object CompatibilityServiceCommands {
    private val operations = setOf(
        "stats", "rules", "feedback", "suggestion", "suggestionCancel", "update", "install",
    )

    fun allowed(operation: String?): Boolean = operation in operations
}
