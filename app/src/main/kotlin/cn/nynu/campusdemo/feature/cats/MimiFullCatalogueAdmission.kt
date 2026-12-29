package cn.nynu.campusdemo.feature.cats

import java.security.MessageDigest
import org.json.JSONObject

/** Private to one approved page. No issued capability is serialized, persisted or sent to JS. */
internal class MimiFullCatalogueAdmission {
    class Confirmed internal constructor(private val fingerprint: ByteArray) {
        fun matches(binding: String): Boolean =
            binding.isNotEmpty() && MessageDigest.isEqual(fingerprint, stamp(binding))
    }

    class Registration internal constructor(private val fingerprint: ByteArray) {
        fun accepted(result: JSONObject?, error: String): Confirmed? {
            if (error.isNotEmpty() || result?.opt("status") != "active" ||
                result.opt("role") !in setOf("user", "admin") ||
                (result.opt("code") as? String)?.matches(DEVICE_CODE) != true) return null
            return Confirmed(fingerprint)
        }
    }
    class Request internal constructor(val id: String)
    sealed interface Offer {
        data object Unavailable : Offer
        data object Duplicate : Offer
        data object Busy : Offer
        data class Start(val ticket: Request) : Offer
    }

    private var registration: Registration? = null
    private var activeBinding: Confirmed? = null
    private var current: Request? = null

    @Synchronized fun registration(binding: String, isCanonical: Boolean): Registration? {
        revoke()
        if (!isCanonical || binding.isEmpty()) return null
        return Registration(stamp(binding)).also { registration = it }
    }

    @Synchronized fun confirm(attempt: Registration, result: JSONObject?, error: String) {
        if (registration !== attempt) return
        registration = null
        activeBinding = attempt.accepted(result, error)
    }

    @Synchronized fun admit(id: String, binding: String): Offer {
        val established = activeBinding ?: return Offer.Unavailable
        if (!established.matches(binding)) {
            revoke()
            return Offer.Unavailable
        }
        val pending = current
        if (pending != null) return if (pending.id == id) Offer.Duplicate else Offer.Busy
        return Offer.Start(Request(id).also { current = it })
    }

    @Synchronized fun owns(ticket: Request): Boolean = current === ticket

    @Synchronized fun finish(ticket: Request): Boolean {
        if (current !== ticket) return false
        current = null
        // One accepted full read; no authority survives the reply, including upgrade/other errors.
        activeBinding = null
        return true
    }

    @Synchronized fun discard(ticket: Request) {
        if (current === ticket) current = null
    }

    @Synchronized fun revoke(): Request? {
        registration = null
        activeBinding = null
        return current.also { current = null }
    }

    companion object {
        private fun stamp(binding: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(binding.toByteArray())
        private val DEVICE_CODE = Regex("[A-Z0-9]{3}-[A-Z0-9]{3}")
    }
}
