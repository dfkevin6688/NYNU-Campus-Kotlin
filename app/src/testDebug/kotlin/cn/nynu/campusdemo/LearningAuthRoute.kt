package cn.nynu.campusdemo

/** Only explicit credential and settings dialogs enter the existing authentication host. */
internal fun learningAuthCommand(module: String, command: String?): String? =
    command?.takeIf { module == "tasks" && (it == "login" || it == "manage") }
