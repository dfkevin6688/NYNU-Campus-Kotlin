package cn.nynu.campusdemo

import org.json.JSONObject

/** Emits each points item in order; the host forwards it to the existing progress hooks. */
internal fun interface IlifeProgress {
    fun emit(item: JSONObject)
}

internal fun interface IlifeClock {
    fun now(): Long
}

internal fun interface IlifeSleeper {
    /** Waits between attempts; returns false when interrupted (stop the run). */
    fun sleep(millis: Long): Boolean
}

internal fun interface IlifeUrlOpener {
    fun open(url: String)
}

/** Interruptible wait used between points attempts; interruption restores the flag and stops the run. */
internal fun sleepInterruptibly(millis: Long): Boolean = try {
    Thread.sleep(millis)
    true
} catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    false
}
