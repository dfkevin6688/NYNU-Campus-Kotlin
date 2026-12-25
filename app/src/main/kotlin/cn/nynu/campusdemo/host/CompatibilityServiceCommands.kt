package cn.nynu.campusdemo

/** The bundled electricity fallback uses the generic request bridge only for the version check. */
internal object CompatibilityServiceCommands {
    fun allowed(operation: String?): Boolean = operation == "update"
}
