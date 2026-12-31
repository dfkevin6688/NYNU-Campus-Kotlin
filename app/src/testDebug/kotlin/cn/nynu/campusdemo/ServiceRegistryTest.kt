package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.library.nativeLibraryLaunch

class ServiceRegistryTest {
    @Test fun everyLegacyServiceIdResolvesWithStableDisplayNameAndSurface() {
        val expected = mapOf(
            "power" to "宿舍电量", "ujing" to "U净洗衣机", "water" to "喝水", "cats" to "咪咪",
            "library" to "图书馆", "catalogue" to "图书馆", "guestCatalogue" to "图书馆",
            "hot" to "今日热点", "ac" to "空调遥控", "tasks" to "学习通", "feedback" to "意见反馈",
            "settings" to "服务设置", "quiz" to "思政刷题",
        )
        assertEquals(expected, serviceNames)
        assertEquals(expected.keys, ServiceRegistry.all.map { it.id }.toSet())
        for ((id, name) in expected) {
            val descriptor = ServiceRegistry.require(id)
            assertEquals(name, descriptor.displayName)
            assertEquals(campusServiceSurface(id), descriptor.surface)
        }
        assertEquals(CampusServiceSurface.LEARNING, ServiceRegistry.surface("tasks"))
        for (id in listOf("feedback", "settings", "catalogue", "guestCatalogue", "ac")) {
            assertEquals(id, CampusServiceSurface.TOOL, ServiceRegistry.surface(id))
        }
        for (id in listOf("power", "library", "water", "ujing", "cats", "hot", "quiz")) {
            assertEquals(id, CampusServiceSurface.FEATURE, ServiceRegistry.surface(id))
        }
        val quiz = ServiceRegistry.require("quiz")
        assertTrue(quiz.guestAllowed)
        assertFalse(quiz.requiresAccount)
        assertEquals(ServiceInit.NONE, quiz.init)
    }

    @Test fun unknownServiceOrCommandFailsSafely() {
        assertNull(ServiceRegistry.find(""))
        assertNull(ServiceRegistry.find("credentials"))
        assertNull(ServiceRegistry.launchTarget("missing"))
        assertNull(ServiceRegistry.launchTarget("power", "unexpected"))
        assertNull(ServiceRegistry.launchTarget("library", "bogus"))
        // Legacy unknown-command rejection is preserved for the personal library alias.
        assertNull(nativeLibraryLaunch("bogus"))
    }

    @Test fun libraryEntriesKeepTheirExistingDistinctBehavior() {
        val public = ServiceRegistry.launchTarget("library", "")
        assertNotNull(public)
        assertEquals("catalogue", public!!.module)
        assertEquals(ServiceKind.CATALOGUE, public.descriptor.kind)
        assertEquals(CampusServiceSurface.TOOL, public.descriptor.surface)
        assertFalse(public.descriptor.requiresAccount)

        val guest = ServiceRegistry.launchTarget("guestCatalogue")
        assertEquals(ServiceKind.GUEST_CATALOGUE, guest!!.descriptor.kind)
        assertTrue(guest.descriptor.guestAllowed)

        val personal = ServiceRegistry.launchTarget("library", "personal")
        assertNotNull(personal)
        assertEquals("library", personal!!.module)
        assertEquals(ServiceKind.LIBRARY, personal.descriptor.kind)
        assertEquals(CampusServiceSurface.FEATURE, personal.descriptor.surface)
        assertEquals(ServiceInit.LIBRARY, personal.descriptor.init)
        assertTrue(personal.descriptor.requiresAccount)
    }

    @Test fun learningCommandsAndGuestPermissionsAreDeclaredOnce() {
        val learning = ServiceRegistry.require("tasks")
        for (command in listOf("", "sync", "full", "scope", "login", "manage", "account")) {
            assertEquals(command, ServiceKind.LEARNING, ServiceRegistry.launchTarget("tasks", command)?.descriptor?.kind)
        }
        assertTrue(learning.allowsCommand("account"))
        assertFalse(learning.allowsCommand("other"))
        val cats = ServiceRegistry.require("cats")
        assertTrue(cats.guestAllowed)
        assertFalse(cats.requiresAccount)
        val power = ServiceRegistry.require("power")
        assertFalse(power.guestAllowed)
        assertTrue(power.requiresAccount)
        // Tools (settings/feedback/climate) never require an account owner in the host.
        for (kind in listOf(ServiceKind.SETTINGS, ServiceKind.FEEDBACK, ServiceKind.CLIMATE)) {
            assertFalse(ServiceRegistry.find(kind).requiresAccount)
        }
    }

    @Test fun initRulesAndKindsAreUnique() {
        assertEquals(ServiceInit.POWER, ServiceRegistry.require("power").init)
        assertEquals(ServiceInit.MIMI, ServiceRegistry.require("cats").init)
        assertEquals(ServiceInit.LIBRARY, ServiceRegistry.require("library").init)
        assertEquals(ServiceInit.UTILITY, ServiceRegistry.require("water").init)
        assertEquals(ServiceInit.UTILITY, ServiceRegistry.require("ujing").init)
        assertEquals(ServiceInit.HOT, ServiceRegistry.require("hot").init)
        assertEquals(ServiceInit.NONE, ServiceRegistry.require("catalogue").init)
        assertEquals(ServiceRegistry.all.size, ServiceRegistry.all.map { it.kind }.toSet().size)
        assertEquals(ServiceRegistry.all.size, ServiceRegistry.all.map { it.id }.toSet().size)
        assertEquals("power", ServiceRegistry.find(ServiceKind.POWER).id)
        assertEquals(toolModules, setOf("ac", "settings", "feedback", "catalogue", "guestCatalogue"))
    }
}
