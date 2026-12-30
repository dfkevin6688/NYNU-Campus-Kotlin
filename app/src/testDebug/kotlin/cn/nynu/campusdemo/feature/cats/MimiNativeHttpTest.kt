package cn.nynu.campusdemo.feature.cats

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiNativeDevice
import cn.nynu.campusdemo.feature.cats.MimiNativeHttp
import cn.nynu.campusdemo.feature.cats.MimiNativeLike
import cn.nynu.campusdemo.feature.cats.MimiNativeOperation
import cn.nynu.campusdemo.feature.cats.MimiNativeProtocol
import cn.nynu.campusdemo.feature.cats.MimiNativeReply

class MimiNativeHttpTest {
    private val binding = "bind-" + "a".repeat(64)
    private val photo = "1234".repeat(8)
    private fun parse(bytes: ByteArray) = JSONObject(bytes.toString(Charsets.UTF_8))
    private fun prepare(
        op: MimiNativeOperation,
        data: JSONObject = JSONObject(),
        protocol: MimiNativeProtocol = MimiNativeProtocol.LegacyV1,
    ) = MimiNativeHttp.prepare(op, binding, data, protocol)

    @Test fun deltaBudgetIncludesBindingAndUtf8OnTheWire() {
        fun body(v: String) = JSONObject().put("version", v).put("known", JSONObject())
        val used = prepare(MimiNativeOperation.Updates, body(""))!!.body.size
        val at = body("a".repeat(24_000 - used))
        val over = body("a".repeat(24_000 - used - 1) + "猫")
        assertTrue(MimiNativeHttp.fitsOrdinaryRequest(binding, at))
        assertFalse(MimiNativeHttp.fitsOrdinaryRequest(binding, over))
        assertEquals(24_000, prepare(MimiNativeOperation.Updates, at)!!.body.size)
        assertNull(prepare(MimiNativeOperation.Updates, over))
    }

    private fun jpeg(): ByteArray = ByteArray(16).apply {
        this[0] = 0xff.toByte(); this[1] = 0xd8.toByte(); this[2] = 0xff.toByte()
        this[lastIndex - 1] = 0xff.toByte(); this[lastIndex] = 0xd9.toByte()
    }

    @Test fun defaultsToLiveV1ButNeverAcceptsCallerTokenPathOrOtherCredentials() {
        val actual = prepare(MimiNativeOperation.Catalogue)!!
        assertEquals("/v1/cats/catalog", actual.path)
        assertEquals(binding, parse(actual.body).getString("token"))
        assertNull(prepare(MimiNativeOperation.Catalogue, JSONObject().put("token", "foreign")))
        assertNull(prepare(MimiNativeOperation.Device, JSONObject().put("path", "/admin")))
        assertNull(prepare(MimiNativeOperation.Device, JSONObject().put("role", "admin")))
        assertNull(MimiNativeHttp.prepare(MimiNativeOperation.Catalogue, "other-token-12345", JSONObject()))
        assertNull(prepare(MimiNativeOperation.Gallery,
            JSONObject().put("cat_id", "test").put("before", "cursor")))
    }

    @Test fun legacyIdentityRequiresAtomicV2HandshakeAndPositiveBooleanReceipt() {
        val payload = JSONObject().put("legacy_token", "legacy-token-synthetic").put("code", "ABC-234")
        assertNull(prepare(MimiNativeOperation.Device, payload))
        val proto = MimiNativeProtocol.StagedV2
        val migration = prepare(MimiNativeOperation.Device, payload, proto)!!
        assertEquals("/v2/mimi/device", migration.path)
        val body = parse(migration.body)
        assertEquals("legacy-token-synthetic", body.getString("legacy_token"))
        assertEquals("preserve_history_v1", body.getString("identity_migration"))
        assertFalse(payload.has("identity_migration"))
        assertNull(prepare(MimiNativeOperation.Device, payload.put("identity_migration", "preserve_history_v1"), proto))
        assertNull(prepare(MimiNativeOperation.Device, JSONObject().put("legacy_token", binding), proto))
        assertEquals("/v1/device", prepare(MimiNativeOperation.Device)!!.path)
        val ordinary = prepare(MimiNativeOperation.Device, JSONObject(), proto)!!
        assertFalse(parse(ordinary.body).has("identity_migration"))
        fun decode(request: MimiNativeHttp.Request, receipt: String = "", status: Int = 200,
                   raw: String = """{"ok":true,"data":{"code":"ABC-234"$receipt}}""") =
            MimiNativeHttp.decode(request, status, "application/json", raw.toByteArray())
        assertTrue(decode(ordinary) is MimiNativeReply.Json)
        assertTrue(decode(migration, ""","identity_migrated":true""") is MimiNativeReply.Json)
        for (value in listOf("false", "1", "null", JSONObject.quote("true"))) {
            assertTrue(decode(migration, ""","identity_migrated":$value""") is MimiNativeReply.Failure)
        }
        assertTrue(decode(migration) is MimiNativeReply.Failure) // Old success with the same code is insufficient.
        val conflict = decode(migration, status = 409,
            raw = """{"ok":false,"error":{"code":"identity_migration_conflict"}}""") as MimiNativeReply.Failure
        assertEquals("identity_migration_conflict", conflict.code)
        val missing = decode(migration, status = 404,
            raw = """{"ok":false,"error":{"code":"legacy_identity_not_found"}}""") as MimiNativeReply.Failure
        assertEquals("legacy_identity_not_found", missing.code)
    }

    @Test fun detailUsesExistingSelectionEntirelyOrExplicitV2Path() {
        val data = JSONObject().put("cat_id", "cat-test")
        val default = prepare(MimiNativeOperation.Detail, data)!!
        val staged = prepare(MimiNativeOperation.Detail, data, MimiNativeProtocol.StagedV2)!!
        assertEquals("/v1/cats/catalog", default.path)
        val legacy = parse(default.body)
        assertEquals("cat-test", legacy.getJSONArray("cover_ids").getString(0))
        assertFalse(legacy.has("cat_id"))
        assertEquals("/v2/mimi/detail", staged.path)
        assertEquals("cat-test", parse(staged.body).getString("cat_id"))
        val matching = """{"version":"12","cats":[{"cat_id":"cat-test"}]}""".toByteArray()
        val result = MimiNativeHttp.decode(default, 200, "application/json", matching) as MimiNativeReply.Json
        assertEquals("cat-test", result.data.getJSONObject("cat").getString("cat_id"))
        val other = """{"version":"12","cats":[{"cat_id":"cat-other"}]}""".toByteArray()
        assertEquals("invalid_response",
            (MimiNativeHttp.decode(default, 200, null, other) as MimiNativeReply.Failure).code)
        val empty = """{"version":"12","cats":[]}""".toByteArray()
        assertEquals("resource_not_found",
            (MimiNativeHttp.decode(default, 200, null, empty) as MimiNativeReply.Failure).code)
    }

    @Test fun legacyLikeRequiresKnownOppositeStateAndNeverSendsTargetAsToggleContract() {
        val data = JSONObject().put("photo_id", photo).put("liked", true)
        assertNull(prepare(MimiNativeOperation.Like, data))
        assertNull(prepare(MimiNativeOperation.Like, data.put("previous_liked", true)))
        val legacy = prepare(MimiNativeOperation.Like, data.put("previous_liked", false))!!
        val oldPayload = parse(legacy.body)
        assertEquals("/v1/cats/like", legacy.path)
        assertFalse(oldPayload.has("liked"))
        assertFalse(oldPayload.has("previous_liked"))
        val target = prepare(MimiNativeOperation.Like, data, MimiNativeProtocol.StagedV2)!!
        assertEquals("/v2/mimi/photo/like", target.path)
        assertTrue(parse(target.body).getBoolean("liked"))
        assertFalse(parse(target.body).has("previous_liked"))
    }

    @Test fun adminScopeCannotWidenFromNullAndIdentityWriteRequiresVersion() {
        val base = JSONObject().put("photo_id", photo)
        assertNotNull(prepare(MimiNativeOperation.AdminDelete, base))
        assertNull(prepare(MimiNativeOperation.AdminDelete, base.put("cat_id", JSONObject.NULL)))
        val scoped = prepare(MimiNativeOperation.AdminDelete, base.put("cat_id", "cat-a"))!!
        assertEquals("cat-a", parse(scoped.body).getString("cat_id"))
        val identity = JSONObject().put("photo_id", photo)
        assertFalse(prepare(MimiNativeOperation.AdminIdentities, identity)!!.mutation)
        identity.put("cat_ids", JSONArray().put("cat-a"))
        assertNull(prepare(MimiNativeOperation.AdminIdentities, identity))
        assertTrue(prepare(MimiNativeOperation.AdminIdentities, identity.put("version", "a".repeat(24)))!!.mutation)
    }

    @Test fun acceptsLegacyImagesAndExplicitBinaryOnlyWhenBodyMatchesKind() {
        val bytes = jpeg()
        val legacy = JSONObject().put("image", "data:image/jpeg;base64," +
            Base64.getEncoder().encodeToString(bytes)).toString().toByteArray()
        val fields = JSONObject().put("photo_id", photo)
        val old = prepare(MimiNativeOperation.Original, fields)!!
        val staged = prepare(MimiNativeOperation.Original, fields, MimiNativeProtocol.StagedV2)!!
        val oldMedia = MimiNativeHttp.decode(old, 200, "application/json", legacy) as MimiNativeReply.Media
        assertArrayEquals(bytes, oldMedia.bytes)
        assertEquals("image/jpeg", oldMedia.mimeType)
        val newMedia = MimiNativeHttp.decode(staged, 200, "image/jpeg", bytes) as MimiNativeReply.Media
        assertArrayEquals(bytes, newMedia.bytes)
        assertTrue(MimiNativeHttp.decode(staged, 200, "image/webp", bytes) is MimiNativeReply.Failure)
        assertTrue(MimiNativeHttp.decode(staged, 200, "application/json", legacy) is MimiNativeReply.Failure)
        assertTrue(MimiNativeHttp.decode(staged, 200, "image/jpeg", bytes.copyOf(14)) is MimiNativeReply.Failure)
    }

    @Test fun stagedEnvelopeAndStableErrorsDoNotTrustServerMessages() {
        val route = prepare(MimiNativeOperation.Ranking, protocol = MimiNativeProtocol.StagedV2)!!
        val body = """{"ok":true,"data":{"remaining":2}}""".toByteArray()
        val response = MimiNativeHttp.decode(route, 200, "application/json", body) as MimiNativeReply.Json
        assertEquals(2, response.data.getInt("remaining"))
        assertTrue(MimiNativeHttp.decode(route, 200, null, """{"remaining":3}""".toByteArray()) is MimiNativeReply.Failure)
        val denied = """{"ok":false,"error":{"code":"forbidden","message":"private debug"}}""".toByteArray()
        val forbidden = MimiNativeHttp.decode(route, 403, "application/json", denied) as MimiNativeReply.Failure
        assertEquals("forbidden", forbidden.code)
        assertFalse("private debug" in forbidden.message)
    }

    @Test fun writesAreNotResentAfterAnUnconfirmedResultOrProtocolMismatch() {
        val fields = JSONObject().put("cat_id", "test-cat")
        val route = prepare(MimiNativeOperation.Vote, fields, MimiNativeProtocol.StagedV2)!!
        var opens = 0
        val fake = FakeConnection(status = 404, response = """{"ok":false,"error":{"code":"route_not_found"}}""")
        val error = MimiNativeHttp.exchange(route, { true }) { path, _ ->
            opens += 1
            assertEquals("/v2/mimi/vote", path)
            fake
        } as MimiNativeReply.Failure
        assertEquals("route_not_found", error.code)
        assertEquals(1, opens)
        assertTrue(fake.disconnected)
        assertEquals(binding, parse(fake.posted.toByteArray()).getString("token"))
        val uncertain = MimiNativeHttp.exchange(route, { true }) { _, _ ->
            opens += 1
            throw IOException("simulated disconnect")
        } as MimiNativeReply.Failure
        assertEquals("confirmation_missing", uncertain.code)
        assertEquals(2, opens)
        val maybeCommitted = MimiNativeHttp.decode(route, 503, "application/json", byteArrayOf())
            as MimiNativeReply.Failure
        assertEquals("confirmation_missing", maybeCommitted.code)
        assertEquals(503, maybeCommitted.status)
    }

    @Test fun pausedMigrationSeparatesExplicitDenialFromUncertainWrites() {
        val v2 = MimiNativeProtocol.StagedV2
        val migration = prepare(MimiNativeOperation.Device,
            JSONObject().put("legacy_token", "fixture-legacy-token-paused"), v2)!!
        val vote = prepare(MimiNativeOperation.Vote, JSONObject().put("cat_id", "test-cat"), v2)!!
        val paused = """{"ok":false,"error":{"code":"identity_migration_paused","message":"untrusted"}}"""
        val conn = FakeConnection(status = 503, response = paused)
        val reply = MimiNativeHttp.exchange(migration, { true }) { _, _ -> conn } as MimiNativeReply.Failure
        assertEquals("identity_migration_paused", reply.code)
        assertFalse("untrusted" in reply.message)
        assertTrue(conn.disconnected)
        for ((route, body) in listOf(vote to paused, migration to paused.replace("false", "true"),
            migration to "{}")) {
            val failure = MimiNativeHttp.decode(route, 503, "application/json", body.toByteArray()) as MimiNativeReply.Failure
            assertEquals("confirmation_missing", failure.code)
        }
    }

    @Test fun retiredScopeCannotStartOrDeliverEvenWhenResponseIsReady() {
        val req = prepare(MimiNativeOperation.Ranking)!!
        var active = false
        val never = MimiNativeHttp.exchange(req, { active }) { _, _ -> error("must not start") }
        assertNull(never)
        active = true
        val conn = FakeConnection(onStatus = { active = false })
        val dropped = MimiNativeHttp.exchange(req, { active }) { _, _ -> conn }
        assertNull(dropped)
        assertTrue(conn.disconnected)
    }

    @Test fun payloadByteLimitsAndResponseBoundsApplyBeforeDecode() {
        val over = JSONObject().put("cat_id", "test").put("text", "喵".repeat(8000))
        assertNull(prepare(MimiNativeOperation.Note, over))
        val node = ByteArrayInputStream(byteArrayOf(0, 1, 2, 3))
        assertNull(MimiNativeHttp.readBounded(node, 3) { true })
        assertNull(MimiNativeHttp.readBounded(ByteArrayInputStream(byteArrayOf(1)), 9) { false })
        assertArrayEquals(byteArrayOf(1), MimiNativeHttp.readBounded(ByteArrayInputStream(byteArrayOf(1)), 9) { true })
    }

    @Test fun deviceAndLikeProjectionsRejectAmbiguousValues() {
        val active = JSONObject("""{"code":"AAA-BBB","role":"admin","status":"active"}""")
        assertTrue(MimiNativeDevice.read(active)!!.admin)
        assertFalse(MimiNativeDevice.read(active.put("status", "blocked"))!!.admin)
        assertNull(MimiNativeDevice.read(active.put("role", true)))
        val result = JSONObject().put("photo_id", photo).put("liked", false).put("likes", 0)
        assertEquals(MimiNativeLike(photo, false, 0), MimiNativeLike.read(result, photo))
        assertNull(MimiNativeLike.read(result, "a".repeat(32)))
        assertNull(MimiNativeLike.read(result.put("likes", "0"), photo))
    }

    private class FakeConnection(
        private val status: Int = 200,
        private val response: String = "{}",
        private val onStatus: () -> Unit = {},
    ) : HttpURLConnection(URL("https://example.invalid/")) {
        val posted = ByteArrayOutputStream()
        var disconnected = false
        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getResponseCode(): Int { onStatus(); return status }
        override fun getContentType() = "application/json"
        override fun getOutputStream() = posted
        override fun getInputStream() = ByteArrayInputStream(response.toByteArray())
        override fun getErrorStream() = ByteArrayInputStream(response.toByteArray())
    }
}
