package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LearningAuthRouteTest {
    @Test fun accountChildCannotAcceptBusinessCommandsOrOtherModules() {
        assertEquals("login", learningAuthCommand("tasks","login"))
        assertEquals("manage", learningAuthCommand("tasks","manage"))
        for (command in listOf(null,"","sync","full","scope","automatic","choose:[]","task-0")) {
            assertNull(learningAuthCommand("tasks",command))
        }
        assertNull(learningAuthCommand("library","login"))
    }
}
