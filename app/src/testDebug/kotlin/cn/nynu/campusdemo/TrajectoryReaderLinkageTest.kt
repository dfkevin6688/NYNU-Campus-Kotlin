package cn.nynu.campusdemo

import android.app.Activity
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.util.function.BiConsumer
import cn.nynu.campusdemo.feature.learning.LearningVault
import cn.nynu.campusdemo.feature.trajectory.TrajectoryReader
import cn.nynu.campusdemo.feature.trajectory.TrajectorySync

class TrajectoryReaderLinkageTest {
    @Test fun nativeReaderCanBeConstructedFromActivityWithoutALegacyHostType() {
        val constructor = TrajectoryReader::class.java.declaredConstructors.single()
        assertEquals(
            listOf(Activity::class.java, FrameLayout::class.java, LearningVault::class.java,
                String::class.java, BiConsumer::class.java),
            constructor.parameterTypes.toList(),
        )
        assertEquals(listOf(IOException::class.java), constructor.exceptionTypes.toList())
    }

    @Test fun compatibilityBridgeUsesTheExistingActivityVaultAndStartCloseAbi() {
        val adapter = TrajectorySync::class.java
        val constructor = adapter.getConstructor(Activity::class.java, FrameLayout::class.java, LearningVault::class.java,
            String::class.java, BiConsumer::class.java)
        assertEquals(listOf(IOException::class.java), constructor.exceptionTypes.toList())
        assertEquals(Void.TYPE, adapter.getMethod("start").returnType)
        assertEquals(Void.TYPE, adapter.getMethod("close").returnType)
    }
}
