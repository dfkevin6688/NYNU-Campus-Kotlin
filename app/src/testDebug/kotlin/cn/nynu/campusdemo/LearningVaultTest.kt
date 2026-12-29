package cn.nynu.campusdemo

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.LocalVault
import cn.nynu.campusdemo.feature.learning.VaultFiles
import cn.nynu.campusdemo.feature.learning.VaultKey
import cn.nynu.campusdemo.feature.learning.VaultLock

class LearningVaultTest {
    private class Files : VaultFiles {
        var bytes: ByteArray? = null
        var autoFlag = false
        var rememberFlag = false
        var failRead = false
        var failWrite = false
        var failErase = false
        var beforeWrite: () -> Unit = {}
        override fun saved() = bytes != null
        override fun auto() = autoFlag
        override fun remember() = rememberFlag
        override fun auto(value: Boolean): Boolean { autoFlag = value; return true }
        override fun remember(value: Boolean): Boolean { rememberFlag = value; return true }
        override fun write(bytes: ByteArray) {
            beforeWrite()
            if (failWrite) throw IOException()
            this.bytes = bytes.clone()
        }
        override fun read(): ByteArray = if (failRead) throw IOException() else bytes?.clone() ?: throw IOException()
        override fun erase(): Boolean { if (!failErase) bytes = null; return !failErase }
    }

    private class Keys : VaultKey {
        private var value: SecretKey? = null
        var revokeFails = false
        override fun load(create: Boolean): SecretKey? {
            if (value == null && create) value = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
            return value
        }
        override fun revoke() {
            if (revokeFails) throw IOException()
            value = null
        }
    }

    private val files = Files()
    private val key = Keys()
    private val lock = VaultLock()
    private val a = LocalVault(files, key, lock)
    private val b = LocalVault(files, key, lock)
    private val use = "test-account"
    private val secret = "synthetic\u0000测😀"

    @Test fun javaModifiedUtfAndAesEnvelopeAreCompatibleInBothDirections() {
        assertTrue(a.save(use, secret))
        val ciphertext = files.bytes!!
        assertFalse(String(ciphertext, Charsets.UTF_8).contains("synthetic"))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key.load(false), GCMParameterSpec(128, ciphertext, 0, 12))
        DataInputStream(ByteArrayInputStream(cipher.doFinal(ciphertext, 12, ciphertext.size - 12))).use {
            assertEquals(use, it.readUTF())
            assertEquals(secret, it.readUTF())
            assertEquals(0, it.available())
        }
        val old = ByteArrayOutputStream()
        DataOutputStream(old).use { it.writeUTF(use); it.writeUTF(secret) }
        cipher.init(Cipher.ENCRYPT_MODE, key.load(false))
        files.bytes = cipher.iv + cipher.doFinal(old.toByteArray())
        assertArrayEquals(arrayOf(use, secret), a.read())
    }

    @Test fun corruptCiphertextAndUnavailableReadDoNotEraseConfirmedSettings() {
        assertTrue(a.save(use, secret))
        val old = files.bytes!!.clone()
        files.failRead = true
        assertNull(a.read())
        assertArrayEquals(old, files.bytes)
        files.failRead = false
        files.bytes!![20] = (files.bytes!![20].toInt() xor 1).toByte()
        assertNull(b.read())
        assertTrue(files.saved())
        assertEquals(7, a.status())
    }

    @Test fun failedWriteAndInvalidInputDoNotAdvanceOrReplaceSavedValue() {
        assertTrue(a.save(use, secret))
        val first = a.revision()
        files.failWrite = true
        assertFalse(b.save(use, "new"))
        assertFalse(b.save("", "new"))
        assertFalse(b.save(use, "x".repeat(257)))
        assertEquals(first, b.revision())
        assertArrayEquals(arrayOf(use, secret), b.read())
    }

    @Test fun onlyCurrentExplicitRejectionErasesCiphertextAndKeepsRemember() {
        assertTrue(a.save(use, secret))
        val first = a.revision()
        assertTrue(b.save(use, "synthetic-new"))
        assertFalse(a.forgetPassword(first))
        assertArrayEquals(arrayOf(use, "synthetic-new"), b.read())
        assertEquals(7, b.status())
        assertTrue(b.forgetPassword(b.revision()))
        assertNull(a.read())
        assertEquals(4, a.status())
        assertFalse(a.setAuto(true))
    }

    @Test fun logoutMustRevokeOrEraseAndClearFlags() {
        assertTrue(a.enableRemember())
        assertEquals(4, a.status())
        assertTrue(a.save(use, secret))
        files.failErase = true
        key.revokeFails = true
        assertFalse(a.forget())
        assertFalse(files.auto())
        assertFalse(files.remember())
        key.revokeFails = false
        assertTrue(a.forget())
        assertNull(a.read())
        files.failErase = false
        assertTrue(a.save(use, secret))
        key.revokeFails = true
        assertTrue(b.forget())
        assertNull(a.read())
        assertEquals(0, b.status())
    }

    @Test fun concurrentLogoutDrainsAnAlreadyStartedSave() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requested = CountDownLatch(1)
        val worker = Executors.newFixedThreadPool(2)
        files.beforeWrite = {
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
        }
        try {
            val save = worker.submit<Boolean> { a.save(use, secret) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val logout = worker.submit<Boolean> { requested.countDown(); b.forget() }
            assertTrue(requested.await(5, TimeUnit.SECONDS))
            assertFalse(logout.isDone)
            release.countDown()
            assertTrue(save.get(5, TimeUnit.SECONDS))
            assertTrue(logout.get(5, TimeUnit.SECONDS))
            assertNull(b.read())
            assertEquals(0, b.status())
        } finally {
            release.countDown()
            worker.shutdownNow()
        }
    }
}
