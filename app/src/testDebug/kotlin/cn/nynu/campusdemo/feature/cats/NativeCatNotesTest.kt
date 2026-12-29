package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.CatNotesWindow
import cn.nynu.campusdemo.feature.cats.NativeCatNotes

class NativeCatNotesTest {
    private class Storage {
        val scopes = mutableMapOf<String,String>()
        var writes = 0
        var writable = true
        fun notes(epoch: String): NativeCatNotes {
            val key = NativeCatNotes.storageKey(epoch)!!
            return NativeCatNotes({scopes[key]},{ raw ->
                if (writable) { scopes[key] = raw; writes++; true } else false
            })
        }
    }

    private fun archive(follows: String = """["cat-a"]""",seen: String = """{"cat-a":0}""") =
        """{"follows":$follows,"seen":$seen}"""

    @Test fun oneImportThenUnfollowAndColdReopenNeverResurrectArchive() {
        val stores = Storage()
        val existing = stores.notes("current-scope")
        assertEquals("0",existing.handle("load","","")!!.getString("revision"))
        assertEquals(0,stores.writes)
        val opened = existing.handle("activate","0",archive())!!
        assertEquals("cat-a",opened.getJSONArray("follows").getString(0))
        assertEquals(0,opened.getJSONObject("seen").getInt("cat-a"))
        assertNotNull(existing.handle("follow","1","""{"id":"cat-a","value":false}"""))
        val reopened = stores.notes("current-scope").handle("activate","0",archive())!!
        assertEquals(0,reopened.getJSONArray("follows").length())
        assertEquals("2",reopened.getString("revision"))
        assertEquals(2,stores.writes)
    }

    @Test fun importsAreStrictBoundedAndRetryNeverJoinsForeignData() {
        val stores = Storage()
        val notes = stores.notes("guest-scope")
        assertNull(notes.handle("activate","0",archive("""["../different"]""")))
        assertNull(notes.handle("activate","0",archive("""["cat-a","cat-a"]""")))
        assertNull(notes.handle("activate","0",archive(seen="""{"cat-a":"1"}""")))
        assertNull(notes.handle("activate","0",archive(seen="""{"cat-a":9007199254740992}""")))
        assertNull(notes.handle("activate","0",archive(seen="""{"cat-a":-1}""")))
        assertNull(notes.handle("activate","0"," ".repeat(NativeCatNotes.MAX_CHARS + 1)))
        stores.writable = false
        assertNull(notes.handle("activate","0",archive()))
        assertEquals("0",notes.handle("load","","")!!.getString("revision"))
        stores.writable = true
        assertNotNull(notes.handle("activate","0",archive("[]","{}")))
        assertEquals(1,stores.writes)
        assertNull(NativeCatNotes.storageKey("../scope"))
    }

    @Test fun explicitSeenZeroAndFallingCountsAreNotMissingOrMonotonic() {
        val notes = Storage().notes("epoch")
        notes.handle("activate","0",archive("[]","{}"))
        val first = notes.handle("seen","1","""{"id":"cat-x","value":6}""")!!
        assertEquals(6,first.getJSONObject("seen").getInt("cat-x"))
        val second = notes.handle("seen","2","""{"id":"cat-x","value":0}""")!!
        assertEquals(0,second.getJSONObject("seen").getInt("cat-x"))
        assertFalse(second.getJSONObject("seen").has("cat-y"))
        assertEquals(second.toString(),notes.handle("seen","3","""{"id":"cat-x","value":0}""").toString())
        assertNull(notes.handle("seen","2","""{"id":"cat-x","value":9}"""))
    }

    @Test fun renderedFollowAndKotlinDirectoryShareOnePersistedCAS() {
        val stores = Storage()
        val notes = stores.notes("local-scope")
        assertNull(notes.confirmedFollows())
        assertNull(notes.toggleRenderedFollow("0","fixture-a",false))
        assertEquals(0,stores.writes)
        val initialized = notes.handle("activate","0",archive("[]","{}"))!!
        assertEquals("1",initialized.getString("revision"))
        assertEquals(emptySet<String>(),notes.confirmedFollows())
        assertNotNull(notes.toggleRenderedFollow("1","fixture-a",false))
        assertEquals(setOf("fixture-a"),notes.confirmedFollows())
        assertNull(notes.toggleRenderedFollow("1","fixture-a",false))
        assertNull(notes.toggleRenderedFollow("2","fixture-a",false))
        assertEquals(2,stores.writes)
        assertEquals(setOf("fixture-a"),stores.notes("local-scope").confirmedFollows())
        assertNull(stores.notes("other-scope").confirmedFollows())
        assertNotNull(notes.toggleRenderedFollow("2","fixture-a",true))
        assertEquals(emptySet<String>(),notes.confirmedFollows())
        assertEquals(3,stores.writes)
    }

    @Test fun detailFollowSurvivesSeenWriteButDoesNotToggleStaleStateOrFailedCommit() {
        val stores = Storage()
        val notes = stores.notes("local-scope")
        notes.handle("activate", "0", archive("[]", "{}"))
        notes.handle("seen", "1", JSONObject().put("id", "cat-a").put("value", 3).toString())
        val (saved, ok) = notes.toggleDetailFollow("1", "cat-a", false)
        assertTrue(ok)
        assertEquals("3", saved!!.getString("revision"))
        assertEquals(3, saved.getJSONObject("seen").getInt("cat-a"))
        assertEquals(setOf("cat-a"), notes.confirmedFollows())
        assertFalse(notes.toggleDetailFollow("1", "cat-a", false).second)
        stores.writable = false
        assertFalse(notes.toggleDetailFollow("3", "cat-a", true).second)
        assertEquals(setOf("cat-a"), notes.confirmedFollows())
        stores.writable = true
        assertTrue(notes.toggleDetailFollow("3", "cat-a", true).second)
        assertEquals(emptySet<String>(), notes.confirmedFollows())
    }

    @Test fun failedRenderedFollowDoesNotRetryOrInitializeOldArchive() {
        val stores = Storage()
        val notes = stores.notes("local-scope")
        val window = CatNotesWindow()
        notes.handle("activate","0",archive("[]","{}"))
        val beforeClear = window.lease("1")
        window.retireLeases()
        assertNull(window.revision(beforeClear))
        stores.writable = false
        assertNull(notes.toggleRenderedFollow("1","fixture-a",false))
        assertEquals(emptySet<String>(),notes.confirmedFollows())
        assertEquals(1,stores.writes)
    }

    @Test fun oldEpochCannotMutateNewEpochAndPhotoClearJustRevokesPageLease() {
        val stores = Storage()
        val old = stores.notes("guest-origin")
        val next = stores.notes("account-origin")
        val page = CatNotesWindow()
        old.handle("activate","0",archive())
        val oldLease = page.lease("1")
        assertEquals("1",page.revision(oldLease))
        page.retireLeases()
        assertNull(page.revision(oldLease))
        assertEquals("1",page.revision(page.lease("1")))
        assertEquals(1,old.handle("load","","")!!.getJSONArray("follows").length())
        assertEquals("0",next.handle("load","","")!!.getString("revision"))
        assertNull(next.handle("seen","1","""{"id":"cat-a","value":0}"""))
        assertNotNull(next.handle("activate","0",archive("[]","{}")))
        assertEquals(0,next.handle("load","","")!!.getJSONArray("follows").length())
    }
}
