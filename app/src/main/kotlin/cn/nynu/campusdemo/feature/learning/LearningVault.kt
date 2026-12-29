package cn.nynu.campusdemo.feature.learning

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.common.identityPrefs

/** Same on-disk format and platform-keystore aliases as the Java maintenance variant. */
internal class LearningVault @JvmOverloads constructor(context: Context, type: String = "learning") {
    private val dir = context.noBackupFilesDir
    private val name = type
    private val place = File(dir, "$type-credentials.v1")
    private val seal = synchronized(locks) { locks.getOrPut(place.absolutePath) { VaultLock() } }
    private val repository = LocalVault(AndroidVaultFiles(dir, name, place), AndroidVaultKey(name), seal)

    private val app = context.applicationContext
    private val scope = NativeExit.gate.revision
    private fun <T> current(fallback: T, work: () -> T): T =
        NativeExit.gate.use(scope, { app.identityPrefs().getBoolean("pendingLogout", false) }, fallback, work)

    fun status() = current(0, repository::status)
    fun enableRemember() = current(false, repository::enableRemember)
    fun setAuto(enabled: Boolean) = current(false) { repository.setAuto(enabled) }
    fun forget() = current(false, repository::forget)
    fun forgetPassword() = current(false) { repository.forgetPassword() }
    fun save(account: String, password: String) = current(false) { repository.save(account, password) }
    fun read(): Array<String>? = current(null, repository::read)
    fun readOwner(): String? {
        val pair = read() ?: return null
        return try {
            pair.getOrNull(0)
        } finally {
            java.util.Arrays.fill(pair, null)
        }
    }
    internal fun revision() = repository.revision()
    internal fun forgetPasswordAt(revision: Long) = current(false) { repository.forgetPassword(revision) }

    /** The coordinated exit owns the freeze and must still be able to revoke its local key. */
    internal fun forgetForExit() = repository.forget()

    companion object {
        private val locks = HashMap<String, VaultLock>()
    }
}

internal class VaultLock {
    // Access only inside synchronized(lock).
    var revision = 0L
}

internal interface VaultFiles {
    fun saved(): Boolean
    fun auto(): Boolean
    fun remember(): Boolean
    fun auto(value: Boolean): Boolean
    fun remember(value: Boolean): Boolean
    fun write(bytes: ByteArray)
    fun read(): ByteArray
    fun erase(): Boolean
}

internal interface VaultKey {
    fun load(create: Boolean): SecretKey?
    fun revoke()
}

private class AndroidVaultFiles(dir: File, type: String, path: File) : VaultFiles {
    private val credentials = AtomicFile(path)
    private val auto = File(dir, "$type-auto-login.v1")
    private val remember = File(dir, "$type-remember-enabled.v1")

    override fun saved() = credentials.baseFile.isFile
    override fun auto() = auto.isFile
    override fun remember() = remember.isFile
    private fun marker(file: File, value: Boolean): Boolean =
        if (value) file.isFile || file.createNewFile() else !file.exists() || file.delete()
    override fun auto(value: Boolean) = marker(auto, value)
    override fun remember(value: Boolean) = marker(remember, value)
    override fun read(): ByteArray = credentials.readFully()
    override fun write(bytes: ByteArray) {
        var stream: FileOutputStream? = null
        try {
            stream = credentials.startWrite()
            stream.write(bytes)
            credentials.finishWrite(stream)
        } catch (e: Exception) {
            if (stream != null) credentials.failWrite(stream)
            throw e
        }
    }

    override fun erase(): Boolean {
        // AtomicFile owns its backup/temp; deleting it also drops interrupted writes.
        credentials.delete()
        return !credentials.baseFile.exists()
    }
}

internal class AndroidVaultKey(type: String) : VaultKey {
    private val alias = "nynu.$type.credentials.v1"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    override fun load(create: Boolean): SecretKey? {
        val value = store().getKey(alias, null) as SecretKey?
        if (value != null || !create) return value
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }
    override fun revoke() { store().deleteEntry(alias) }
}

/** All read/write/delete operations for a particular namespace take the same process lock. */
internal class LocalVault(private val files: VaultFiles, private val key: VaultKey, private val lock: VaultLock) {
    fun revision() = synchronized(lock) { lock.revision }

    fun status() = synchronized(lock) {
        val saved = files.saved()
        (if (!saved) 0 else if (files.auto()) 3 else 1) or (if (saved || files.remember()) 4 else 0)
    }

    private inline fun attempt(block: () -> Boolean): Boolean = try { block() } catch (_: Exception) { false }

    fun enableRemember() = synchronized(lock) {
        attempt { if (files.saved()) files.auto(true) else files.remember(true) }
    }

    fun setAuto(enabled: Boolean) = synchronized(lock) {
        attempt { (!enabled || files.saved()) && files.auto(enabled) }
    }

    fun forgetPassword(expected: Long? = null) = synchronized(lock) {
        if (expected != null && expected != lock.revision) return@synchronized false
        lock.revision++
        val cleared = attempt { files.erase() }
        val disabled = attempt { files.auto(false) }
        val remember = attempt { files.remember(true) }
        cleared && disabled && remember
    }

    fun forget() = synchronized(lock) {
        lock.revision++
        val revoked = attempt { key.revoke(); true }
        val erased = attempt { files.erase() }
        val disabled = attempt { files.auto(false) }
        val cleared = attempt { files.remember(false) }
        (revoked || erased) && disabled && cleared
    }

    fun save(account: String, password: String) = synchronized(lock) {
        if (!valid(account, password)) return@synchronized false
        var plain: ByteArray? = null
        try {
            val buffer = WipeableBuffer()
            try {
                DataOutputStream(buffer).use {
                    it.writeUTF(account)
                    it.writeUTF(password)
                    plain = buffer.toByteArray()
                }
            } finally { buffer.wipe() }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key.load(true))
            val iv = cipher.iv
            if (iv.size != 12) return@synchronized false
            files.write(iv + cipher.doFinal(requireNotNull(plain)))
            lock.revision++
            val saved = files.saved()
            if (saved) attempt { files.auto(true) }
            saved
        } catch (_: Exception) {
            false
        } finally {
            plain?.fill(0)
        }
    }

    fun read(): Array<String>? = synchronized(lock) {
        var plain: ByteArray? = null
        try {
            val bytes = files.read()
            if (bytes.size !in 29..4096) return@synchronized null
            val stored = key.load(false) ?: return@synchronized null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, stored, GCMParameterSpec(128, bytes, 0, 12))
            plain = cipher.doFinal(bytes, 12, bytes.size - 12)
            DataInputStream(ByteArrayInputStream(plain)).use {
                val account = it.readUTF()
                val password = it.readUTF()
                if (it.available() == 0 && valid(account, password)) arrayOf(account, password) else null
            }
        } catch (_: Exception) {
            null
        } finally {
            plain?.fill(0)
        }
    }

    private fun valid(account: String, password: String) = account.length in 1..128 && password.length in 1..256

    private class WipeableBuffer : ByteArrayOutputStream(1200) {
        fun wipe() { buf.fill(0) }
    }
}
