package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiFirstGalleryReply

class MimiFirstGalleryReplyTest {
    @Test fun onlyExistingOrdinaryFirstPageUsesScopedResponseDelivery() {
        assertTrue(MimiFirstGalleryReply.isExistingFirstPage("""{"cat_id":"fixture-cat","limit":6}"""))
        assertFalse(MimiFirstGalleryReply.isExistingFirstPage("""{"cat_id":"fixture-cat","limit":12,"before":"opaque"}"""))
        assertFalse(MimiFirstGalleryReply.isExistingFirstPage("""{"cat_id":"fixture-cat","limit":6,"before":null}"""))
        assertFalse(MimiFirstGalleryReply.isExistingFirstPage("""{"cat_id":"fixture-cat","limit":6,"revision":"whatever"}"""))
        assertFalse(MimiFirstGalleryReply.isExistingFirstPage("""{"cat_id":"../bad","limit":6}"""))
        assertFalse(MimiFirstGalleryReply.isExistingFirstPage("x".repeat(4097)))
    }

    @Test fun reusedNumericIdCannotReplaceTheActualPageOrExitGeneration() {
        data class Document(val reusedId: Int)
        val original = Document(1)
        val sameNumber = Document(1)
        val reply = MimiFirstGalleryReply(original,8)
        assertTrue(reply.owns(original,8,true))
        assertFalse(reply.owns(sameNumber,8,true))
        assertFalse(reply.owns(original,9,true))
        assertFalse(reply.owns(original,8,false))
        assertFalse(reply.owns(null,8,true))
    }
}
