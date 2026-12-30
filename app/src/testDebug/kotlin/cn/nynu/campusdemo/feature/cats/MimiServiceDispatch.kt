package cn.nynu.campusdemo.feature.cats

import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier

/** Chooses at most one existing owner for an app request on the UI turn; owns no transport or eligibility. */
internal object MimiServiceDispatch {
    @JvmStatic
    fun enqueue(
        operation: String?,
        postToUi: Consumer<Runnable>,
        currentPageAllowsDispatch: BooleanSupplier,
        tryNativeGallery: BooleanSupplier,
        tryNativeCatalogue: BooleanSupplier,
        originalDispatch: Runnable,
    ) {
        postToUi.accept(Runnable {
            if (!currentPageAllowsDispatch.asBoolean) return@Runnable
            val accepted = when (operation) {
                "catGallery" -> tryNativeGallery.asBoolean
                "catCatalog", "catUpdates" -> tryNativeCatalogue.asBoolean
                else -> false
            }
            if (!accepted) originalDispatch.run()
        })
    }

    /** Preserves the original dispatch and treats existing reply witnesses as optional. */
    @JvmStatic
    fun <Witness : Any> forwardOriginal(
        operation: String?,
        sourcePresent: Boolean,
        stillOwned: BooleanSupplier,
        binding: Supplier<Witness?>,
        like: Supplier<Witness?>,
        admin: Supplier<Witness?>,
        ordinary: Consumer<Witness?>,
        registration: Consumer<Witness>,
    ) {
        val bound = if (operation == "device" && stillOwned.asBoolean) binding.get() else null
        if (bound != null) {
            registration.accept(bound)
            return
        }
        val witness = if (sourcePresent && stillOwned.asBoolean) {
            try {
                when (operation) {
                    "catLike" -> like.get()
                    "catDelete" -> admin.get()
                    else -> null
                }
            } catch (_: RuntimeException) {
                // Observation cannot prevent the original dispatch.
                null
            }
        } else null
        ordinary.accept(witness)
    }
}
