package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.AlbumPageInfo
import cn.nynu.campusdemo.feature.cats.MimiArchiveFollow
import cn.nynu.campusdemo.feature.cats.MimiArchiveFollowClaims
import cn.nynu.campusdemo.feature.cats.PublicAlbum

class MimiArchiveFollowTest {
    private val nonce = "3".repeat(32)
    private val a = PublicAlbum("a",emptyList(),AlbumPageInfo(false,false,false),"scopeview:1")

    private fun page(serial: Int, album: String = a.id, visit: String = a.visit!!): JSONObject =
        JSONObject().put("kind","detail").put("album",album).put("visit",visit).put("follow",
            JSONObject().put("action","cat-local-follow-" + nonce + "-" + serial).put("lease","1:2").put("before",false))

    @Test fun onlyGenuinePreparedCompleteLocalControlIsEligible() {
        val value = MimiArchiveFollow.fromPage(page(1))!!
        assertEquals("1:2",value.lease)
        assertFalse(value.followed)
        assertNull(MimiArchiveFollow.fromPage(page(1).put("kind","review")))
        assertNull(MimiArchiveFollow.fromPage(page(1,visit = "invalid")))
        val missing = page(1)
        missing.getJSONObject("follow").remove("lease")
        assertNull(MimiArchiveFollow.fromPage(missing))
    }

    @Test fun rapidClicksAndOldOrOtherArchivesCannotConsumeAnotherOffer() {
        val owner = MimiArchiveFollowClaims()
        val first = MimiArchiveFollow.fromPage(page(1))!!
        assertFalse(owner.claim(first,null))
        assertTrue(owner.claim(first,a))
        assertFalse(owner.claim(first,a))
        assertFalse(owner.claim(first,a.copy(id = "b")))
        assertFalse(owner.claim(first,a.copy(visit = "scopeview:3")))
        val fresh = MimiArchiveFollow.fromPage(page(2,visit = "scopeview:3"))!!
        assertTrue(owner.claim(fresh,a.copy(visit = "scopeview:3")))
        assertFalse(owner.claim(first,a))
    }
}
