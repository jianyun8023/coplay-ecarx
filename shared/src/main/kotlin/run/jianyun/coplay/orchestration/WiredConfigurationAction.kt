package run.jianyun.coplay.orchestration

internal enum class WiredConfigurationAction(val diagnostic: String) {
    USE("reuse-descriptors"),
    USE_WITHOUT_APPLE_ETHERNET("reuse-without-apple-ethernet"),
    REQUEST_TRANSITION("request-transition"),
    REJECT("reject-missing-configuration"),
    ;

    companion object {
        fun choose(
            found: Boolean,
            carPlayMode: Boolean,
            transitionsTried: Int,
            maximumTransitions: Int,
            sessionAlreadyStarted: Boolean = false,
        ) = entries[ControllerLifecycleCore.configuration(found, carPlayMode, sessionAlreadyStarted,
            transitionsTried, maximumTransitions)]

        fun fallbackAfterRejection(found: Boolean, carPlayMode: Boolean, sessionAlreadyStarted: Boolean = false): Boolean =
            ControllerLifecycleCore.configurationFallback(found, carPlayMode, sessionAlreadyStarted)
    }
}
