package it.mariodelucia.podsmanager

import java.util.concurrent.CopyOnWriteArraySet

/** Stato condiviso tra servizio e interfaccia (tutto sul thread principale). */
object PodsRepository {
    var status: PodsStatus? = null
        private set
    var connected: Boolean = false
        private set
    var deviceName: String? = null
        private set

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun setStatus(s: PodsStatus?) {
        status = s
        notifyListeners()
    }

    fun setConnection(isConnected: Boolean, name: String?) {
        connected = isConnected
        deviceName = name
        notifyListeners()
    }

    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun notifyListeners() {
        listeners.forEach { it() }
    }
}
