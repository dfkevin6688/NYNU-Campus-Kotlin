package cn.nynu.campusdemo.feature.library

import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier

/** One confirmed native renewal may hand off the write script once, even if verification fails. */
internal class LibraryRenewAttempt : BooleanSupplier {
    private val reserved = AtomicBoolean()
    override fun getAsBoolean() = reserved.compareAndSet(false, true)
}
