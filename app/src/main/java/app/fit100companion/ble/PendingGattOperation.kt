package app.fit100companion.ble

import kotlinx.coroutines.CompletableDeferred

/** The kinds of GATT operation a connection waits for, one callback each. */
internal enum class GattOperation { CONNECT, DISCOVER, MTU, DESCRIPTOR_WRITE, WRITE }

/**
 * The one GATT operation a connection is waiting for. A callback only answers it when it is of
 * the pending kind: Android also delivers callbacks nobody asked for, such as an MTU change
 * another app on the phone negotiated, and those are ignored.
 */
internal class PendingGattOperation {
    private class Waiting(val kind: GattOperation, val result: CompletableDeferred<Any?> = CompletableDeferred())

    @Volatile private var waiting: Waiting? = null

    /** Starts one operation and waits for its callback. The caller runs only one at a time. */
    suspend fun await(kind: GattOperation, start: () -> Unit): Any? {
        val current = Waiting(kind)
        waiting = current
        try {
            start()
            return current.result.await()
        } finally {
            waiting = null
        }
    }

    fun complete(kind: GattOperation, value: Any? = Unit) {
        waiting?.takeIf { it.kind == kind }?.result?.complete(value)
    }

    fun fail(kind: GattOperation, error: Throwable) {
        waiting?.takeIf { it.kind == kind }?.result?.completeExceptionally(error)
    }

    /** Fails whatever is pending, for a connection that went away. */
    fun failAny(error: Throwable) {
        waiting?.result?.completeExceptionally(error)
    }
}
