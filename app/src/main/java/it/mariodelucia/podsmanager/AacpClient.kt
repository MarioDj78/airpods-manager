package it.mariodelucia.podsmanager

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.Build
import android.os.ParcelUuid
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.util.concurrent.Executors

/**
 * Collegamento diretto con le AirPods tramite il protocollo Apple (AACP) su L2CAP classico,
 * PSM 0x1001. Formato dei pacchetti dalla documentazione pubblica del progetto LibrePods.
 * Funziona senza root su Android 16 QPR3, ColorOS/OxygenOS 16 e realme UI 7.
 */
class AacpClient(
    private val onPacket: (ByteArray) -> Unit,
    private val onState: (connected: Boolean, info: String) -> Unit
) {
    companion object {
        private const val PSM = 0x1001
        private const val TYPE_L2CAP = 3

        private val HANDSHAKE = bytes(0x00, 0x00, 0x04, 0x00, 0x01, 0x00, 0x02, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        private val SET_FEATURES = bytes(0x04, 0x00, 0x04, 0x00, 0x4D, 0x00, 0xFF, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        private val REQUEST_NOTIFICATIONS = bytes(0x04, 0x00, 0x04, 0x00, 0x0F, 0x00, 0xFF, 0xFF, 0xFF, 0xFF)

        // Identificatori dei comandi di controllo (opcode 0x09)
        const val ID_LISTENING_MODE = 0x0D
        const val ID_PERSONALIZED_VOLUME = 0x26
        const val ID_CONVERSATION_AWARENESS = 0x28
        const val ID_CASE_SOUNDS = 0x31
        const val ID_ALLOW_OFF = 0x34

        const val MODE_OFF = 1
        const val MODE_ANC = 2
        const val MODE_TRANSPARENCY = 3
        const val MODE_ADAPTIVE = 4

        fun control(id: Int, value: Int) = bytes(0x04, 0x00, 0x04, 0x00, 0x09, 0x00, id, value, 0x00, 0x00, 0x00)

        private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    }

    private val writer = Executors.newSingleThreadExecutor()

    @Volatile
    var connected = false
        private set

    @Volatile
    private var connecting = false

    @Volatile
    private var socket: BluetoothSocket? = null

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice) {
        if (connected || connecting) return
        connecting = true
        Thread({
            var reason = "collegamento chiuso"
            var reader: Thread? = null
            try {
                val s = openSocket(device)
                socket = s
                handshakeAck = false
                featuresAck = false

                // Lettura in un thread separato, così possiamo aspettare le conferme
                reader = Thread({
                    try {
                        val input = s.inputStream
                        val buf = ByteArray(2048)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            val p = buf.copyOf(n)
                            if (n >= 4 && p[0].toInt() == 0x01 && p[2].toInt() == 0x04) handshakeAck = true
                            if (n >= 6 && p[0].toInt() == 0x04 && (p[4].toInt() and 0xFF) == 0x2B) featuresAck = true
                            onPacket(p)
                        }
                    } catch (_: Throwable) {
                    }
                }, "aacp-read").apply { isDaemon = true; start() }

                val out = s.outputStream
                out.write(HANDSHAKE)
                waitFor(2_000) { handshakeAck }
                out.write(SET_FEATURES)
                waitFor(2_000) { featuresAck }
                out.write(REQUEST_NOTIFICATIONS)
                Thread.sleep(300)

                connected = true
                connecting = false
                onState(true, "attivo (conferme: avvio=${yn(handshakeAck)}, funzioni=${yn(featuresAck)}; socket: $lastCtor)")
                reader.join()
            } catch (e: Throwable) {
                reason = "${e.javaClass.simpleName}: ${e.message}"
            } finally {
                connected = false
                connecting = false
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                socket = null
                onState(false, reason)
            }
        }, "aacp").apply { isDaemon = true }.start()
    }

    @Volatile
    private var handshakeAck = false

    @Volatile
    private var featuresAck = false

    private fun yn(b: Boolean) = if (b) "sì" else "no"

    private fun waitFor(timeoutMs: Long, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(25)
    }

    fun send(packet: ByteArray) {
        writer.execute {
            try {
                socket?.outputStream?.write(packet)
            } catch (_: Exception) {
            }
        }
    }

    fun close() {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
    }

    /**
     * Crea un socket L2CAP classico (API nascosta di Android) e lo collega.
     * I costruttori cambiano tra versioni e aggiornamenti dei produttori, quindi gli argomenti
     * vengono costruiti in base alla firma trovata (con o senza BluetoothAdapter iniziale,
     * con eventuali parametri extra in coda).
     */
    @SuppressLint("MissingPermission")
    private fun openSocket(device: BluetoothDevice): BluetoothSocket {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            HiddenApiBypass.addHiddenApiExemptions("Landroid/bluetooth/BluetoothSocket;")
        }
        @Suppress("DEPRECATION")
        val adapter = BluetoothAdapter.getDefaultAdapter()
        val ctors = BluetoothSocket::class.java.declaredConstructors.sortedBy { it.parameterTypes.size }
        val errors = mutableListOf<String>()
        for (secure in listOf(false, true)) {
            for (ctor in ctors) {
                val args = buildArgs(ctor.parameterTypes, device, adapter, secure) ?: continue
                try {
                    ctor.isAccessible = true
                    val s = ctor.newInstance(*args) as BluetoothSocket
                    s.connect()
                    lastCtor = ctor.parameterTypes.joinToString(",") { it.simpleName }
                    return s
                } catch (e: Throwable) {
                    val cause = (e.cause ?: e)
                    errors += "${cause.javaClass.simpleName}: ${cause.message}"
                }
            }
        }
        if (errors.isEmpty()) {
            val all = ctors.joinToString(" | ") { c -> c.parameterTypes.joinToString(",") { it.simpleName } }
            throw IllegalStateException("costruttore non trovato: $all")
        }
        throw IllegalStateException(errors.distinct().joinToString(" / "))
    }

    @Volatile
    var lastCtor: String = ""
        private set

    private fun buildArgs(
        types: Array<Class<*>>,
        device: BluetoothDevice,
        adapter: BluetoothAdapter?,
        secure: Boolean
    ): Array<Any?>? {
        val names = types.map { it.simpleName }
        var i = 0
        val out = mutableListOf<Any?>()
        if (names.firstOrNull() == "BluetoothAdapter") {
            if (adapter == null) return null
            out.add(adapter)
            i = 1
        }
        val rest = names.drop(i)
        val formA = listOf("BluetoothDevice", "int", "boolean", "boolean", "int", "ParcelUuid")
        val formB = listOf("int", "int", "boolean", "boolean", "BluetoothDevice", "int", "ParcelUuid")
        val base: List<Any?> = when {
            rest.size >= formA.size && rest.take(formA.size) == formA ->
                listOf(device, TYPE_L2CAP, secure, secure, PSM, null)
            rest.size >= formB.size && rest.take(formB.size) == formB ->
                listOf(TYPE_L2CAP, -1, secure, secure, device, PSM, null)
            else -> return null
        }
        out.addAll(base)
        // Parametri aggiuntivi: valori neutri
        for (t in types.drop(i + base.size)) {
            out.add(when (t) {
                java.lang.Boolean.TYPE -> false
                Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                else -> if (t.isPrimitive) return null else null
            })
        }
        return out.toTypedArray()
    }
}
