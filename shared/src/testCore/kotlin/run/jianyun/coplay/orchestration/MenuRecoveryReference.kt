package run.jianyun.coplay.orchestration

object MenuRecoveryReference {
    fun failure(existingManual: Boolean, incomingManual: Boolean): Pair<Boolean, Boolean> =
        (existingManual != true) to incomingManual

    fun exit(hasFailure: Boolean, startup: Boolean, manual: Boolean, reconnect: Boolean,
        handshake: Boolean, recoveryPending: Boolean, hasController: Boolean): ConnectionRecovery.MenuExit {
        if (hasFailure && (startup || manual) && !reconnect) return ConnectionRecovery.MenuExit.REPLAY_FAILURE
        if (handshake) return ConnectionRecovery.MenuExit.HANDSHAKE_IN_PROGRESS
        if ((reconnect || recoveryPending) && hasController) return ConnectionRecovery.MenuExit.RESTART
        return ConnectionRecovery.MenuExit.START_IF_READY
    }
}
