package run.jianyun.coplay.transport

internal object UsbConfigurationSelection {
    data class Outcome(
        val target: Int,
        val selected: Boolean,
        val before: Int?,
        val after: Int?,
        val detached: List<Int>,
    ) {
        val wrongConfiguration: Boolean get() = !selected && after != null && after != target

        val resetFailed: Boolean get() = !selected && before == target

        fun diagnostic(): String =
            "USB configuration select target=$target ok=$selected before=${before ?: "unknown"} " +
                "detached=${detached.joinToString(",").ifEmpty { "none" }} after=${after ?: "unknown"}" +
                if (selected && before == target) " action=reset-active" else ""
    }

    fun select(
        target: Int,
        interfaceIds: List<Int>,
        setConfiguration: () -> Boolean,
        activeConfiguration: () -> Int?,
        detach: (Int) -> Boolean,
        reopen: () -> Unit,
    ): Outcome? {
        val before = activeConfiguration()
        if (setConfiguration()) {
            return if (before == target) Outcome(target, selected = true, before, before, emptyList()) else null
        }
        val after = activeConfiguration()
        if (before != target && after == target) return Outcome(target, selected = false, before, after, emptyList())
        val detached = interfaceIds.distinct().sorted().filter(detach)
        if (detached.isNotEmpty()) reopen()
        val selected = setConfiguration()
        return Outcome(target, selected, before, activeConfiguration(), detached)
    }
}
