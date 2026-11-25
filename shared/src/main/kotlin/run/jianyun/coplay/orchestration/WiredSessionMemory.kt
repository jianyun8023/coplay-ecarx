package run.jianyun.coplay.orchestration

internal object WiredSessionMemory {
    @Volatile private var startedOn: String? = null

    fun started(deviceName: String) {
        startedOn = deviceName
    }

    fun startedOn(deviceName: String): Boolean = startedOn == deviceName

    internal fun clear() {
        startedOn = null
    }
}
