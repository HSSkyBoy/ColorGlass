package dev.glass.soundbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceProfileTest {
    @Test fun selectScansContractsInPriorityOrder() {
        val attempts = mutableListOf<DeviceProfile>()
        val selected = DeviceProfile.select {
            attempts += it
            it == DeviceProfile.ACE_6
        }
        assertEquals(listOf(DeviceProfile.ONEPLUS_15, DeviceProfile.ACE_6), attempts)
        assertEquals(DeviceProfile.ACE_6, selected)
        assertEquals(DeviceProfile.ONEPLUS_15, DeviceProfile.select { true })
        assertNull(DeviceProfile.select { false })
    }

    class LegacyView { @JvmField var mVolumeBackgroundBlurDrawable: Any? = null }
    class PlatformOwner { @JvmField var panelBackground: Any? = null }
    class PlatformView { @JvmField val blurHostHelper = PlatformOwner() }
    class LegacyHost { fun resolveVisualCapsuleInto(rect: android.graphics.Rect) = Unit }
    class PlatformHost { fun resolveVisualShapeInto(rect: android.graphics.Rect) = Unit }

    @Test fun reflectiveContractsMatchActualFieldChains() {
        DeviceProfile.verifyContract(DeviceProfile.ACE_6, LegacyView::class.java, LegacyHost::class.java)
        DeviceProfile.verifyContract(DeviceProfile.ONEPLUS_15, PlatformView::class.java, PlatformHost::class.java)
    }

    @Test(expected = NoSuchMethodException::class)
    fun mismatchedSliderInterfaceIsRejected() {
        DeviceProfile.verifyContract(DeviceProfile.ONEPLUS_15, PlatformView::class.java, LegacyHost::class.java)
    }

    @Test(expected = NoSuchFieldException::class)
    fun missingNestedBackgroundIsRejected() {
        DeviceProfile.verifyContract(DeviceProfile.ONEPLUS_15, LegacyView::class.java, PlatformHost::class.java)
    }
}
