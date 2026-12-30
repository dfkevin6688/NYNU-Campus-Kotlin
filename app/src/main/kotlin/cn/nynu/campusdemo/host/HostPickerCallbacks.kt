package cn.nynu.campusdemo.host

import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Predicate
import java.util.function.Supplier

/** One Activity-result lease for the app's existing chooser. The host retains platform URI policy. */
internal class HostPickerCallbacks<Owner : Any, Result : Any> {
    private class Pending<Owner, Result>(val owner: Owner, val callback: Consumer<Result?>)
    private var pending: Pending<Owner, Result>? = null

    fun launch(
        owner: Owner?,
        callback: Consumer<Result?>,
        approvedPage: BooleanSupplier,
        launchExistingIntent: Runnable,
    ): Boolean {
        if (owner == null || pending != null || !approvedPage.asBoolean) {
            callback.accept(null)
            return true
        }
        val lease = Pending(owner, callback)
        pending = lease
        return try {
            launchExistingIntent.run()
            true
        } catch (_: Exception) {
            if (pending === lease) pending = null
            false
        }
    }

    fun completeActivityResult(
        requestCode: Int,
        successfulResult: Boolean,
        ownsCurrentPage: Predicate<Owner>,
        pickedByPlatform: Supplier<Result?>,
        existingCameraFallback: Supplier<Result?>,
    ) {
        if (requestCode == ACTIVITY_REQUEST_CODE) {
            complete(successfulResult, ownsCurrentPage, pickedByPlatform, existingCameraFallback)
        }
    }

    private fun complete(
        successfulResult: Boolean,
        ownsCurrentPage: Predicate<Owner>,
        pickedByPlatform: Supplier<Result?>,
        existingCameraFallback: Supplier<Result?>,
    ) {
        val previous = pending ?: return
        pending = null
        if (!ownsCurrentPage.test(previous.owner)) return
        val selected = if (successfulResult) pickedByPlatform.get() ?: existingCameraFallback.get() else null
        previous.callback.accept(selected)
    }

    /** Activity destruction abandons the old page's result rather than delivering into it. */
    fun forget() {
        pending = null
    }

    companion object {
        const val ACTIVITY_REQUEST_CODE = 77
    }
}
