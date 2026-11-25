package run.jianyun.coplay.orchestration

internal object DashboardMapEligibility {
    fun permits(initialUrl: String?, physicalOutputVisible: Boolean, stream: Int, uiShown: Boolean, closed: Boolean): Boolean {
        ControllerLifecycleCore.requireNative()
        return NativeControllerDashboard.permits(initialUrl, physicalOutputVisible, stream, uiShown, closed)
    }
}
