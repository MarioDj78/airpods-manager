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

    /** Ultima batteria nota della custodia (la trasmette solo con una cuffia dentro). */
    var lastCaseBattery: Int? = null
        private set
    var lastCaseTime: Long = 0L
        private set

    // Collegamento diretto (AACP)
    var aacpConnected = false
    var aacpInfo: String = "non ancora provato"
    var listeningMode: Int? = null
    var requestedMode: Int? = null
    var requestedAt: Long = 0L
    var conversationAwareness: Boolean? = null
    var personalizedVolume: Boolean? = null
    var caseSounds: Boolean? = null
    var preciseLeft: Int? = null
    var preciseRight: Int? = null
    var preciseCase: Int? = null
    var preciseLeftCharging = false
    var preciseRightCharging = false
    var preciseCaseCharging = false

    fun resetAacp() {
        aacpConnected = false
        listeningMode = null
        conversationAwareness = null
        personalizedVolume = null
        caseSounds = null
        preciseLeft = null
        preciseRight = null
        preciseCase = null
    }

    /** Batterie da mostrare: quelle precise se disponibili, altrimenti quelle BLE. */
    fun leftLevel(): Int? = preciseLeft ?: status?.left
    fun rightLevel(): Int? = preciseRight ?: status?.right
    fun leftCharging(): Boolean = if (preciseLeft != null) preciseLeftCharging else status?.leftCharging == true
    fun rightCharging(): Boolean = if (preciseRight != null) preciseRightCharging else status?.rightCharging == true

    fun changed() = notifyListeners()

    @Volatile
    var findMode = false

    // Diagnostica
    @Volatile
    var rawCount: Long = 0L
    var scanInfo: String = "non avviata"
    var connectionDetail: String = ""
    var packetCount: Long = 0L
        private set
    var connectionSource: String = "-"
    var musicActive: Boolean = false
    private val events = ArrayDeque<String>()

    fun countPacket() {
        packetCount++
    }

    fun log(msg: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ITALY).format(java.util.Date())
        events.addFirst("$t  $msg")
        while (events.size > 30) events.removeLast()
        notifyListeners()
    }

    fun eventsText(): String = events.joinToString("\n")

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun setStatus(s: PodsStatus?) {
        status = s
        s?.caseBattery?.let {
            lastCaseBattery = it
            lastCaseTime = s.timestamp
        }
        notifyListeners()
    }

    fun setConnection(isConnected: Boolean, name: String?) {
        connected = isConnected
        deviceName = name
        notifyListeners()
    }

    fun restoreCase(level: Int?, time: Long) {
        if (lastCaseBattery == null && level != null) {
            lastCaseBattery = level
            lastCaseTime = time
        }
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
