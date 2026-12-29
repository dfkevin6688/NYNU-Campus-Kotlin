package cn.nynu.campusdemo

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase as PlainDb
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import android.util.Base64
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import cn.nynu.campusdemo.feature.learning.AndroidVaultKey
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherDb

/** Never fall back to a plaintext or empty replacement for an existing database. */
internal object CampusEncryptedStore {
    const val PLAIN = "native-campus.db"
    const val SEALED = "native-campus.protected.db"
    private const val STAGE = "native-campus.protected.import"
    private val ownedTables = setOf("session", "terms", "lessons", "academics", "room_master_table", "android_metadata")

    fun open(app: Context, build: (String, ByteArray) -> CampusDb): CampusDb {
        System.loadLibrary("sqlcipher")
        val legacy = app.getDatabasePath(PLAIN)
        val target = app.getDatabasePath(SEALED)
        val stage = app.getDatabasePath(STAGE)
        check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
        return RandomAccessFile(File(app.noBackupFilesDir, "campus-db.lock"), "rw").use { lock ->
            lock.channel.lock().use {
                val proof = AtomicFile(File(app.noBackupFilesDir, "campus-db-import.sha256"))
                val key = secret(app, create = !target.exists())
                try {
                    if (!target.exists() && legacy.exists()) {
                        if (stage.exists()) check(PlainDb.deleteDatabase(stage))
                        val initial = fingerprint(legacy)
                        copyPlain(legacy, stage, key)
                        // Exercise the real Room migrations and identity check while the original is untouched.
                        verifiedRoom(STAGE, key, build).close()
                        check(!File(stage.path+"-wal").exists() && !File(stage.path+"-journal").exists())
                        verifyCipher(stage, key)
                        RandomAccessFile(stage, "rw").use { it.fd.sync() }
                        check(initial.contentEquals(fingerprint(legacy)))
                        val stream = proof.startWrite()
                        try { stream.write(initial); proof.finishWrite(stream) } catch (e: Throwable) { proof.failWrite(stream); throw e }
                        syncDirectory(app.noBackupFilesDir)
                        Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                        syncDirectory(target.parentFile!!)
                    }
                    // The normal path only needs a cheap header check here; verifiedRoom's
                    // SQLCipher open is the authoritative key/schema check. Opening the same
                    // encrypted DB a second time with verifyCipher cost ~486ms on Xiaomi 13
                    // and delayed the first Home frame by a full second. The full integrity
                    // verification is still used for the legacy import staging copy below.
                    if (target.exists()) verifyEncryptedHeader(target)
                    val room = verifiedRoom(SEALED, key, build)
                    try {
                        if (legacy.exists()) {
                            // A crash after rename but before cleanup is retried here. The sole writer cannot
                            // return the Room handle until the validated, durable target is authoritative.
                            syncDirectory(target.parentFile!!)
                            val checkKey = secret(app, create = false)
                            try { check(java.security.MessageDigest.isEqual(checkKey, key)) } finally { checkKey.fill(0) }
                            val expected = proof.openRead().use { it.readBytes() }
                            check(expected.contentEquals(fingerprint(legacy))) { "旧库与已验证快照不同，保留两份待确认" }
                            check(PlainDb.deleteDatabase(legacy))
                            syncDirectory(target.parentFile!!)
                        }
                        proof.delete()
                        room
                    } catch (failure: Throwable) { room.close(); throw failure }
                } finally { key.fill(0) }
            }
        }
    }

    private fun verifiedRoom(name: String, key: ByteArray, build: (String, ByteArray) -> CampusDb): CampusDb {
        // The Room helper owns this copy for subsequent pooled connection reopens.
        val db = build(name, key.copyOf())
        try {
            check(db.openHelper.writableDatabase.version == 5)
            return db
        } catch (error: Throwable) { db.close(); throw error }
    }

    private fun fingerprint(main: File): ByteArray {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        for (suffix in listOf("", "-wal", "-journal")) {
            val f = File(main.path + suffix)
            digest.update(if (f.exists()) 1.toByte() else 0.toByte())
            if (f.exists()) {
                digest.update(java.nio.ByteBuffer.allocate(8).putLong(f.length()).array())
                java.security.DigestInputStream(f.inputStream().buffered(), digest).use { input ->
                    val buf = ByteArray(32 * 1024)
                    while (input.read(buf) != -1) {}
                }
            }
        }
        return digest.digest()
    }
    private fun syncDirectory(dir: File) {
        val fd = Os.open(dir.path, OsConstants.O_RDONLY, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }

    private fun secret(app: Context, create: Boolean): ByteArray {
        val file = AtomicFile(File(app.noBackupFilesDir, "campus-db-key.v1"))
        val vault = AndroidVaultKey("campus-room")
        val encrypted = try { file.openRead().use { it.readBytes() } } catch (_: java.io.FileNotFoundException) { null }
        val aes = checkNotNull(vault.load(create && encrypted == null))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (encrypted != null) {
            check(encrypted.size == 12 + 44 + 16)
            cipher.init(Cipher.DECRYPT_MODE, aes, GCMParameterSpec(128, encrypted, 0, 12))
            return cipher.doFinal(encrypted, 12, encrypted.size - 12)
        }
        check(create)
        val random = ByteArray(32).also(SecureRandom()::nextBytes)
        val bytes = try { Base64.encode(random, Base64.NO_WRAP) } finally { random.fill(0) }
        try {
            cipher.init(Cipher.ENCRYPT_MODE, aes)
            check(cipher.iv.size == 12)
            val wrapped = cipher.iv + cipher.doFinal(bytes)
            val stream = file.startWrite()
            try { stream.write(wrapped); file.finishWrite(stream) }
            catch (e: Throwable) { file.failWrite(stream); throw e }
            syncDirectory(app.noBackupFilesDir)
            return bytes
        } catch (error: Throwable) { bytes.fill(0); throw error }
    }

    private fun raw(file: File, key: ByteArray, flags: Int) = CipherDb.openDatabase(
        file.path, key, null, flags, { _, _ -> throw IllegalStateException("加密数据库不可读，保留原文件") }, null)

    private fun verifyCipher(file: File, key: ByteArray, full: Boolean = true) {
        verifyEncryptedHeader(file)
        raw(file, key, CipherDb.OPEN_READONLY).use { db ->
            check(db.version in 1..5)
            if (full) {
                check(db.rawQuery("PRAGMA cipher_integrity_check", emptyArray<String>()).use { !it.moveToFirst() })
                check(db.rawQuery("PRAGMA integrity_check", emptyArray<String>()).use { it.moveToFirst() && it.getString(0) == "ok" })
            }
        }
    }

    private fun verifyEncryptedHeader(file: File) {
        check(file.isFile && file.length() > 16)
        val header = ByteArray(16)
        RandomAccessFile(file, "r").use { it.readFully(header) }
        check(!header.contentEquals("SQLite format 3\u0000".toByteArray()))
    }

    private fun cell(c: Cursor, i: Int): Any? = when(c.getType(i)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
        Cursor.FIELD_TYPE_STRING -> c.getString(i)
        Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
        else -> error("不支持的数据类型")
    }

    private fun copyPlain(source: File, dest: File, key: ByteArray) {
        // SQLite reads committed WAL frames. Do not copy live DB files or run checkpoint on the original.
        PlainDb.openDatabase(source.path, null, PlainDb.OPEN_READONLY, { error("原数据库无法读取，未改动") }).use { old ->
            check(old.version in 1..4 && old.isDatabaseIntegrityOk)
            raw(dest, key, CipherDb.CREATE_IF_NECESSARY or CipherDb.OPEN_READWRITE).use { out ->
                val tables = linkedMapOf<String,String>()
                old.rawQuery("SELECT type,name,sql FROM sqlite_master WHERE sql IS NOT NULL ORDER BY name", null).use { schema ->
                    while (schema.moveToNext()) {
                        val name = schema.getString(1)
                        // The four audited Room schemas have only their own tables and SQLite autoindexes.
                        check(schema.getString(0) == "table" && name in ownedTables)
                        tables[name] = schema.getString(2)
                    }
                }
                check(tables.keys.containsAll(listOf("session","lessons","terms","room_master_table")))
                out.beginTransaction()
                try {
                    for ((name, ddl) in tables) {
                        if (name == "android_metadata") out.execSQL("DROP TABLE IF EXISTS android_metadata")
                        out.execSQL(ddl)
                        val query = "SELECT * FROM " + name + " ORDER BY rowid"
                        old.rawQuery(query, null).use { src ->
                            val sql = "INSERT INTO " + name + " VALUES (" + List(src.columnCount) {"?"}.joinToString(",") + ")"
                            while (src.moveToNext()) out.execSQL(sql, Array<Any?>(src.columnCount){cell(src,it)})
                        }
                        old.rawQuery(query, null).use { src ->
                            out.rawQuery(query, emptyArray<String>()).use { copy ->
                                while (src.moveToNext()) {
                                    check(copy.moveToNext() && copy.columnCount == src.columnCount)
                                    for (i in 0 until src.columnCount) {
                                        val left = cell(src,i); val right = cell(copy,i)
                                        check(src.getType(i)==copy.getType(i) && if (left is ByteArray) right is ByteArray && left.contentEquals(right) else left==right)
                                    }
                                }
                                check(!copy.moveToNext())
                            }
                        }
                    }
                    out.version = old.version
                    out.setTransactionSuccessful()
                } finally { out.endTransaction() }
            }
        }
        verifyCipher(dest, key)
    }
}
