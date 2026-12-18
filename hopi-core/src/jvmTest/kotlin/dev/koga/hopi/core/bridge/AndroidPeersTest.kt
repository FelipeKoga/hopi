package dev.koga.hopi.core.bridge

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AndroidPeersTest {
    @Test
    fun onAPhoneOrEmulatorOnlyShellAndTheAppItselfAreRead() {
        val phone = AndroidPeers.hostSimulator("Pixel 8", "tensor")
        assertFalse(phone)
        assertTrue(AndroidPeers.admits(2000, 10123, phone))
        assertTrue(AndroidPeers.admits(10123, 10123, phone))
        assertFalse(AndroidPeers.admits(10124, 10123, phone))
        assertFalse(AndroidPeers.admits(0, 10123, phone))
    }

    @Test
    fun onlyDroidsimByModelAndHardwareReadsEveryPeer() {
        assertTrue(AndroidPeers.admits(501, 10123, AndroidPeers.hostSimulator("droidsim", "droidsim")))
        // An emulator or phone that only names one of them is not APKSim.
        assertFalse(AndroidPeers.admits(501, 10123, AndroidPeers.hostSimulator("droidsim", "ranchu")))
        assertFalse(AndroidPeers.admits(501, 10123, AndroidPeers.hostSimulator("sdk_gphone64_arm64", "droidsim")))
        assertFalse(AndroidPeers.admits(501, 10123, AndroidPeers.hostSimulator(null, null)))
    }
}
