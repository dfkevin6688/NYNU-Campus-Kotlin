package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.host.HostServiceLayers

class HostServiceLayersTest {
    private class Fixture {
        val calls = mutableListOf<String>()
        val layers = HostServiceLayers<String>(
            { page, canAccess -> calls += "$page/a11y:$canAccess" },
            { layer, visible -> calls += "$layer/visible:$visible" },
            { layer -> calls += "$layer/top" },
        )

        fun mount() = layers.mount("native","back",
            { calls += "$it/full" }, { calls += "$it/header" })

        fun verification(visible: Boolean, page: () -> String?, web: Boolean) =
            layers.presentVerification(visible, page, { web }, { surface, overlay ->
                HostViewPresentation.updateUnderlay(surface, overlay,
                    { v, showing -> calls += "$v/visible:$showing" },
                    { v, allowed -> calls += "$v/a11y:$allowed" },
                    { v -> calls += "$v/top" })
            }, { calls += "verified-ui:$it" })
    }

    @Test fun nativeOnlyMountKeepsOriginalTwoSlotsAndNoAbsentWebViewSideEffects() {
        val f = Fixture()
        f.mount()
        f.mount()
        f.layers.present(null,web = false,verifying = false)
        HostLocalPageEvents.resume({ null }, { error("native tab has no old page") })
        assertEquals(listOf("native/full","back/header"), f.calls)
    }

    @Test fun aRealAttachedWebSurfaceAndNativePanelKeepExactZOrderAndAccessibility() {
        val f = Fixture()
        f.mount()
        f.calls.clear()
        f.layers.present("hosted",web = false,verifying = false)
        assertEquals(listOf("hosted/a11y:false","native/visible:true","back/visible:false","native/top"), f.calls)
        f.calls.clear()
        f.layers.present("hosted",web = true,verifying = false)
        assertEquals(listOf("hosted/a11y:true","native/visible:false","back/visible:true","back/top"), f.calls)
    }

    @Test fun officialVerificationPresentationMasksBothLayersThenRestoresWebOrCompose() {
        val f = Fixture()
        f.mount()
        for (web in listOf(true,false)) {
            f.calls.clear()
            f.verification(true,{ "hosted" },web)
            assertEquals(listOf("hosted/visible:false","hosted/a11y:false","verified-ui:true",
                "hosted/a11y:false","native/visible:false","back/visible:false"),f.calls)
            f.calls.clear()
            f.verification(false,{ "hosted" },web)
            val expectedTail = if (web) listOf("hosted/a11y:true","native/visible:false","back/visible:true","back/top")
                else listOf("hosted/a11y:false","native/visible:true","back/visible:false","native/top")
            assertEquals(listOf("hosted/visible:true","hosted/a11y:true","hosted/top","verified-ui:false") + expectedTail, f.calls)
        }
    }

    @Test fun foregroundSeedsExistingWebPageEventsOnlyAndDoesNotReattachOrRaiseLayers() {
        val f = Fixture()
        f.mount()
        f.layers.present("old",web = true,verifying = false)
        f.calls.clear()
        HostViewActivity.foregroundStop({ f.calls += "background:$it" }) { f.calls += "platform-stop" }
        HostViewActivity.foregroundStart({ f.calls += "platform-start" }, { 30L }) { f.calls += "foreground:$it" }
        val page = HostLocalPageEvents.Evaluate { js, _ ->
            f.calls += if ("refreshSystemTheme" in js) "theme" else "web-resume"
        }
        HostLocalPageEvents.resume({ page }, { true })
        assertEquals(listOf("background:0","platform-stop","platform-start","foreground:30","theme","web-resume"),f.calls)
        f.layers.present("replacement",web = false,verifying = false)
        assertEquals(listOf("replacement/a11y:false","native/visible:true","back/visible:false","native/top"), f.calls.takeLast(4))
    }

    @Test fun verificationRefreshSamplesCurrentViewAgainAndDestroyedLayersCannotBeRaised() {
        val f = Fixture()
        f.mount()
        var screen: String? = "old"
        f.calls.clear()
        f.layers.presentVerification(false,{screen},{true},{ page, _ -> f.calls += "$page/underlay" },
            { f.calls += "publish"; screen = "new" })
        assertEquals(listOf("old/underlay","publish","new/a11y:true","native/visible:false","back/visible:true","back/top"),f.calls)
        f.calls.clear()
        f.layers.forget()
        f.layers.present("late",web = true,verifying = false)
        assertTrue(f.calls.isEmpty())
    }
}
