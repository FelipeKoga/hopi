package dev.koga.hopi.core.bridge

/**
 * Which peers the Android bridge reads the key line from.
 *
 * On Android only adb's shell (uid 2000) and the app's own uid get that far; any other peer is
 * closed unread. APKSim runs the app as one host process and shows every peer as the host user, so
 * that check can never pass there: on droidsim (model and hardware both `droidsim`) every peer gets
 * to the key line instead. The key is still required either way, and the host trusts an APKSim
 * device only when it detects APKSim itself (docs/APKSIM.md).
 */
internal object AndroidPeers {
    const val SHELL_UID: Int = 2000
    const val DROIDSIM: String = "droidsim"

    /** The app runs on APKSim's droidsim, as the device itself reports it. */
    fun hostSimulator(model: String?, hardware: String?): Boolean = model == DROIDSIM && hardware == DROIDSIM

    fun admits(uid: Int, ownUid: Int, hostSimulator: Boolean): Boolean =
        uid == SHELL_UID || uid == ownUid || hostSimulator
}
