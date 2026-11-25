package run.jianyun.coplay.bluetooth

import run.jianyun.coplay.airplay.NativeMedia

internal object NativeBtProfileGuard {
    init { NativeMedia.requireAvailable() }

    @JvmStatic external fun yieldMode(mediaOnly: Boolean, adapterEnabled: Boolean, mediaAudioAllowed: Boolean): Int
    @JvmStatic external fun armDelayMs(mode: Int, adapterDelaySeconds: Int): Long
    @JvmStatic external fun pausedByUs(applied: Boolean, appliedModeIsAdapter: Boolean, adapterOff: Boolean): Boolean

    @JvmStatic external fun restorePhase(ownershipMatches: Boolean, returned: Boolean): Int
    @JvmStatic external fun shouldPassivelyObserveBootRadio(earlyBoot: Boolean, initialState: Int, ownedPause: Boolean): Boolean
    @JvmStatic external fun shouldAttemptRecovery(applied: Boolean, hasSession: Boolean, recoveryPending: Boolean): Boolean
    @JvmStatic external fun rejectAdapterReady(ownedPause: Boolean, initialState: Int, observeBootRadio: Boolean): Boolean
}
