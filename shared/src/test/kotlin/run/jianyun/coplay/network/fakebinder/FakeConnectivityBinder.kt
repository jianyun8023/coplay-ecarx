package run.jianyun.coplay.network.fakebinder

interface FakeConnectivity {
    fun startTethering(type: Int, receiver: Any?, showProvisioningUi: Boolean, callerPackage: String)
}

private class FakeProxy(private val reject: Throwable? = null) : FakeConnectivity {
    val calls = mutableListOf<List<Any?>>()

    override fun startTethering(type: Int, receiver: Any?, showProvisioningUi: Boolean, callerPackage: String) {
        reject?.let { throw it }
        calls += listOf(type, receiver, showProvisioningUi, callerPackage)
    }
}

fun fakeProxy(reject: Throwable? = null): Any = FakeProxy(reject)

@Suppress("UNCHECKED_CAST")
fun fakeCalls(proxy: Any): List<List<Any?>> = (proxy as FakeProxy).calls
