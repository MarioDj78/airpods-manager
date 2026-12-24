package it.mariodelucia.podsmanager

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Servizio in primo piano: ascolta le AirPods via Bluetooth LE, aggiorna la notifica,
 * mette in pausa/riprende la musica quando togli/rimetti le cuffie e avvisa a batteria scarica.
 */
class PodsService : Service() {

    companion object {
        private const val CH_STATUS = "status"
        private const val CH_ALERT = "alerts"
        private const val NOTIF_ID = 1
        private const val MIN_RSSI = -85          // ignora AirPods lontane (di altre persone)
        private const val STALE_MS = 30_000L      // dopo 30 s senza segnale: "non rilevate"
        private const val LOW_BATTERY = 20

        /** Client del collegamento diretto, usato anche dall'interfaccia per i comandi. */
        @Volatile
        var aacp: AacpClient? = null

        fun sendControl(id: Int, value: Int) {
            val client = aacp
            if (client == null || !client.connected) {
                PodsRepository.log("Comando 0x%02X=%d non inviato: collegamento non attivo".format(id, value))
                return
            }
            PodsRepository.log("Inviato: 0x%02X = %d".format(id, value))
            client.send(AacpClient.control(id, value))
            val sentAt = System.currentTimeMillis()
            mainHandler.postDelayed({
                if (id == AacpClient.ID_LISTENING_MODE && (lastControlRx[id] ?: 0L) < sentAt) {
                    PodsRepository.log("Nessuna risposta dalle cuffie a 0x%02X".format(id))
                }
            }, 2_500)
        }

        private val mainHandler = Handler(Looper.getMainLooper())
        private val lastControlRx = mutableMapOf<Int, Long>()

        /** Salva la posizione attuale del telefono come "ultima posizione nota" delle cuffie. */
        @SuppressLint("MissingPermission")
        fun saveLocationNow(ctx: Context) {
            val p = Prefs(ctx)
            if (!p.saveLocation) return
            if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_COARSE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return
            val lm = ctx.getSystemService(android.location.LocationManager::class.java) ?: return
            fun store(l: android.location.Location?) {
                if (l != null) p.storeLocation(l.latitude, l.longitude, l.accuracy, System.currentTimeMillis())
            }
            val providers = listOf(android.location.LocationManager.FUSED_PROVIDER,
                android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
                .filter { try { lm.isProviderEnabled(it) } catch (_: Exception) { false } }
            // Subito l'ultima posizione conosciuta, poi una lettura fresca se possibile
            providers.mapNotNull { try { lm.getLastKnownLocation(it) } catch (_: Exception) { null } }
                .maxByOrNull { it.time }?.let { store(it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val prov = providers.firstOrNull() ?: return
                try {
                    lm.getCurrentLocation(prov, null, ctx.mainExecutor) { store(it) }
                } catch (_: Exception) {
                }
            }
        }

        fun start(ctx: Context) {
            if (!Perms.hasBluetooth(ctx)) return
            ContextCompat.startForegroundService(ctx, Intent(ctx, PodsService::class.java))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var audio: AudioManager
    private lateinit var nm: NotificationManager
    private var adapter: BluetoothAdapter? = null
    private var a2dp: BluetoothProfile? = null
    private var headset: BluetoothProfile? = null
    private var missingSince = 0L

    private var scanning = false
    private var scanMode = -1
    private var lastLid: Boolean? = null
    private var lastNotifText = ""

    // Rilevamento orecchio
    private var stableEarCount = -1
    private var pausedByUs = false
    private var earCountBeforePause = 0

    private val lowBatteryAlerted = mutableSetOf<String>()
    private var filterLevel = 0
    private var scanLevel = -1
    private var scanWatchdogStart = 0L
    private val scanWatchdog = Runnable {
        if (scanning && PodsRepository.connected && PodsRepository.rawCount == scanWatchdogStart && filterLevel < 2) {
            filterLevel++
            PodsRepository.log("Nessun segnale: ricerca con filtro livello $filterLevel")
            updateScanning()
        }
    }
    private var lastAacpAttempt = 0L
    private var aacpFailures = 0
    private var aacpDevice: BluetoothDevice? = null

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { handleResult(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            PodsRepository.scanInfo = "errore $errorCode (livello $filterLevel)"
            PodsRepository.log("Ricerca Bluetooth fallita: codice $errorCode")
            // Con il filtro rifiutato, passa al livello successivo
            if (filterLevel < 2) filterLevel++
            handler.postDelayed({ updateScanning() }, 5_000)
        }
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            handler.postDelayed({ refreshConnection() }, 600)
        }
    }

    private val headsetListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            headset = proxy
            refreshConnection()
        }

        override fun onServiceDisconnected(profile: Int) {
            headset = null
        }
    }

    /** Dispositivi associati che risultano collegati (metodo nascosto isConnected). */
    @SuppressLint("MissingPermission")
    private fun bondedConnected(): List<BluetoothDevice> = try {
        val m = BluetoothDevice::class.java.getMethod("isConnected")
        adapter?.bondedDevices?.filter {
            try { m.invoke(it) as Boolean } catch (_: Throwable) { false }
        } ?: emptyList()
    } catch (_: Throwable) {
        emptyList()
    }

    @SuppressLint("MissingPermission")
    private fun looksLikeAirPods(d: BluetoothDevice): Boolean = try {
        val n = d.name ?: ""
        n.contains("AirPods", true) || n.contains("Pods", true) ||
            (d.bluetoothClass?.majorDeviceClass == android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO)
    } catch (_: SecurityException) {
        false
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            a2dp = proxy
            refreshConnection()
        }

        override fun onServiceDisconnected(profile: Int) {
            a2dp = null
            refreshConnection()
        }
    }

    private val staleCheck = object : Runnable {
        override fun run() {
            val s = PodsRepository.status
            if (s != null && System.currentTimeMillis() - s.timestamp > STALE_MS) {
                PodsRepository.setStatus(null)
                updateNotification()
            }
            handler.postDelayed(this, 10_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        audio = getSystemService(AudioManager::class.java)
        nm = getSystemService(NotificationManager::class.java)
        adapter = getSystemService(BluetoothManager::class.java)?.adapter

        PodsRepository.restoreCase(prefs.lastCaseBattery.takeIf { it >= 0 }, prefs.lastCaseTime)
        createChannels()
        if (!startInForeground()) return

        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        ContextCompat.registerReceiver(this, btReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        try {
            adapter?.getProfileProxy(this, profileListener, BluetoothProfile.A2DP)
            adapter?.getProfileProxy(this, headsetListener, BluetoothProfile.HEADSET)
        } catch (_: SecurityException) {
        }

        aacp = AacpClient(
            onPacket = { p -> handler.post { onAacpPacket(p) } },
            onState = { ok, info -> handler.post { onAacpState(ok, info) } }
        )

        handler.post(staleCheck)
        updateScanning()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateScanning()
        return START_STICKY
    }

    override fun onDestroy() {
        aacp?.close()
        aacp = null
        stopScan()
        handler.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(btReceiver)
        } catch (_: Exception) {
        }
        a2dp?.let { adapter?.closeProfileProxy(BluetoothProfile.A2DP, it) }
        headset?.let { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        super.onDestroy()
    }

    // ---------- Foreground & notifiche ----------

    private fun startInForeground(): Boolean {
        return try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else 0
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), type)
            true
        } catch (_: Exception) {
            stopSelf()
            false
        }
    }

    private fun createChannels() {
        nm.createNotificationChannel(
            NotificationChannel(CH_STATUS, getString(R.string.channel_status), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun fmt(v: Int?, charging: Boolean): String =
        if (v == null) "--" else "$v%" + if (charging) " ⚡" else ""

    private fun notificationText(): Pair<String, String> {
        val s = PodsRepository.status
        val title = s?.modelName
            ?: if (PodsRepository.connected) "Cuffie connesse" else "In attesa delle AirPods"
        val text = if (s != null) {
            val caseText = PodsRepository.preciseCase?.let { fmt(it, PodsRepository.preciseCaseCharging) }
                ?: s.caseBattery?.let { fmt(it, s.caseCharging) }
                ?: PodsRepository.lastCaseBattery?.let { "$it% (ultima)" } ?: "--"
            "Sx ${fmt(PodsRepository.leftLevel(), PodsRepository.leftCharging())}  ·  Dx ${fmt(PodsRepository.rightLevel(), PodsRepository.rightCharging())}  ·  Custodia $caseText"
        } else {
            "Apri la custodia o indossa le cuffie"
        }
        return title to text
    }

    private fun buildNotification(): Notification {
        val (title, text) = notificationText()
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CH_STATUS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)
            .build()
    }

    @SuppressLint("MissingPermission")
    private fun updateNotification() {
        val (title, text) = notificationText()
        val key = title + text
        if (key == lastNotifText) return
        lastNotifText = key
        try {
            nm.notify(NOTIF_ID, buildNotification())
        } catch (_: Exception) {
        }
    }

    // ---------- Connessione Bluetooth ----------

    @SuppressLint("MissingPermission")
    private fun refreshConnection() {
        val a2dpDevs = try { a2dp?.connectedDevices ?: emptyList() } catch (_: SecurityException) { emptyList() }
        val hfpDevs = try { headset?.connectedDevices ?: emptyList() } catch (_: SecurityException) { emptyList() }
        val bonded = bondedConnected().filter { looksLikeAirPods(it) }
        // Preferisci dispositivi audio con nome AirPods
        val all = (a2dpDevs + hfpDevs + bonded).distinctBy { it.address }
        val devices = all.sortedByDescending { d ->
            try { if ((d.name ?: "").contains("AirPods", true)) 1 else 0 } catch (_: SecurityException) { 0 }
        }
        PodsRepository.connectionDetail = "A2DP ${a2dpDevs.size} · vivavoce ${hfpDevs.size} · associati collegati ${bonded.size}"
        val name = try {
            devices.firstOrNull()?.name
        } catch (_: SecurityException) {
            null
        }
        // Riserva: uscita audio Bluetooth attiva (non richiede permessi)
        val audioBt = try {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
        } catch (_: Exception) {
            false
        }
        val rawConnected = devices.isNotEmpty() || audioBt
        // Evita connetti/disconnetti nello stesso istante: la disconnessione vale dopo 4 s
        val now = System.currentTimeMillis()
        val connected = if (rawConnected) {
            missingSince = 0L
            true
        } else if (PodsRepository.connected) {
            if (missingSince == 0L) missingSince = now
            if (now - missingSince < 4_000) {
                handler.postDelayed({ refreshConnection() }, 4_200)
                true
            } else false
        } else false
        PodsRepository.connectionSource = when {
            a2dpDevs.isNotEmpty() -> "A2DP"
            hfpDevs.isNotEmpty() -> "vivavoce"
            bonded.isNotEmpty() -> "dispositivo associato"
            devices.isNotEmpty() -> "A2DP"
            audioBt -> "uscita audio"
            a2dp == null -> "nessuna (profilo A2DP non disponibile)"
            else -> "nessuna"
        }
        if (connected != PodsRepository.connected) {
            if (connected) {
                handler.removeCallbacks(scanWatchdog)
                scanWatchdogStart = PodsRepository.rawCount
                handler.postDelayed(scanWatchdog, 15_000)
                // Nuova connessione: il collegamento diretto riparte da zero
                lastAacpAttempt = 0L
                aacpFailures = 0
            }
            PodsRepository.log(if (connected) "Cuffie connesse (${PodsRepository.connectionSource})" else "Cuffie disconnesse")
            if (!connected) saveLocationNow(this)
            if (connected && prefs.popupEnabled) {
                // Aspetta un attimo che arrivino le batterie
                handler.postDelayed({ BatteryPopup.show(this) }, 1_800)
            }
        }
        PodsRepository.setConnection(connected, name)
        if (!connected) resetEarState()

        // Collegamento diretto: prova quando le cuffie sono connesse (max 1 tentativo ogni 30 s)
        val dev = devices.firstOrNull()
        if (dev != null) {
            aacpDevice = dev
            tryAacp()
        } else if (!connected) {
            aacp?.close()
        }
        updateScanning()
        updateNotification()
    }

    // ---------- Scansione BLE ----------

    @SuppressLint("MissingPermission")
    private fun updateScanning() {
        val ad = adapter ?: return
        if (!ad.isEnabled || !Perms.hasBluetooth(this)) {
            PodsRepository.scanInfo = if (!ad.isEnabled) "Bluetooth spento" else "permesso mancante"
            stopScan()
            return
        }
        // Risparmio batteria: col collegamento diretto attivo i dati arrivano da lì,
        // quindi la scansione Bluetooth resta al minimo
        val wantMode = when {
            PodsRepository.findMode -> ScanSettings.SCAN_MODE_LOW_LATENCY
            PodsRepository.aacpConnected -> ScanSettings.SCAN_MODE_LOW_POWER
            PodsRepository.connected -> ScanSettings.SCAN_MODE_BALANCED
            else -> ScanSettings.SCAN_MODE_LOW_POWER
        }
        if (scanning && wantMode == scanMode && filterLevel == scanLevel) return
        stopScan()

        val scanner = ad.bluetoothLeScanner ?: return
        // Livello 0: filtro preciso; 1: solo dispositivi Apple; 2: nessun filtro (filtro nel codice).
        // Alcuni aggiornamenti dei produttori rompono i filtri con maschera.
        val filters: List<ScanFilter>? = when (filterLevel) {
            0 -> listOf(
                ScanFilter.Builder()
                    .setManufacturerData(AirPodsParser.APPLE_COMPANY_ID, AirPodsParser.FILTER_DATA, AirPodsParser.FILTER_MASK)
                    .build()
            )
            1 -> listOf(ScanFilter.Builder().setManufacturerData(AirPodsParser.APPLE_COMPANY_ID, ByteArray(0)).build())
            else -> null
        }
        val settings = ScanSettings.Builder()
            .setScanMode(wantMode)
            .setReportDelay(0)
            .build()
        try {
            scanner.startScan(filters, settings, scanCallback)
            scanning = true
            scanMode = wantMode
            scanLevel = filterLevel
            PodsRepository.scanInfo = "attiva (livello $filterLevel)"
            // Se in 15 secondi non arriva nulla, prova un filtro meno restrittivo
            val before = PodsRepository.rawCount
            handler.removeCallbacks(scanWatchdog)
            scanWatchdogStart = before
            handler.postDelayed(scanWatchdog, 15_000)
        } catch (e: Exception) {
            scanning = false
            PodsRepository.scanInfo = "non avviata: ${e.javaClass.simpleName}"
            PodsRepository.log("Ricerca Bluetooth non avviata: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning) return
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        scanning = false
    }

    private fun handleResult(result: ScanResult) {
        PodsRepository.rawCount++
        val data = result.scanRecord?.getManufacturerSpecificData(AirPodsParser.APPLE_COMPANY_ID)
        val parsed = AirPodsParser.parse(data, result.rssi, System.currentTimeMillis()) ?: return
        // Una cuffia a volte non comunica la propria batteria: tieni l'ultimo valore per 2 minuti
        val prevSt = PodsRepository.status
        val st = if (prevSt != null && prevSt.modelId == parsed.modelId &&
            parsed.timestamp - prevSt.timestamp < 120_000
        ) parsed.copy(
            left = parsed.left ?: prevSt.left,
            right = parsed.right ?: prevSt.right
        ) else parsed
        if (st.rssi < (if (PodsRepository.findMode) -100 else MIN_RSSI)) return
        PodsRepository.countPacket()
        // Se la connessione non risulta ancora, ricontrolla (es. A2DP non ancora pronto)
        if (!PodsRepository.connected && PodsRepository.packetCount % 20 == 0L) refreshConnection()

        // Se ci sono altre AirPods vicine, resta su quelle con il segnale più forte
        val cur = PodsRepository.status
        if (cur != null && cur.modelId != st.modelId &&
            st.timestamp - cur.timestamp < 10_000 && st.rssi < cur.rssi
        ) return

        PodsRepository.setStatus(st)
        st.lidOpen?.let { lid ->
            if (lid && lastLid == false && st.rssi >= -65 && prefs.popupEnabled) BatteryPopup.show(this)
            lastLid = lid
        }
        st.caseBattery?.let {
            if (it != prefs.lastCaseBattery) prefs.lastCaseBattery = it
            prefs.lastCaseTime = st.timestamp
        }
        updateNotification()
        if (PodsRepository.connected) {
            if (!PodsRepository.aacpConnected) {
                handleEar(st)
                checkBattery(st)
            }
        }
    }

    // ---------- Collegamento diretto (AACP) ----------

    private fun tryAacp() {
        val client = aacp ?: return
        val dev = aacpDevice ?: return
        if (client.connected) return
        val now = System.currentTimeMillis()
        if (now - lastAacpAttempt < 30_000) return
        lastAacpAttempt = now
        PodsRepository.aacpInfo = "collegamento in corso…"
        PodsRepository.changed()
        client.connect(dev)
    }

    private val seenOpcodes = mutableSetOf<Int>()

    private fun onAacpState(ok: Boolean, info: String) {
        seenOpcodes.clear()
        if (ok) {
            PodsRepository.aacpConnected = true
            PodsRepository.aacpInfo = "attivo"
            aacpFailures = 0
            PodsRepository.log("Collegamento diretto attivo")
            resetEarState()
        } else {
            val wasConnected = PodsRepository.aacpConnected
            PodsRepository.resetAacp()
            PodsRepository.aacpInfo = info
            PodsRepository.log("Collegamento diretto: $info")
            resetEarState()
            // Riprova con attese crescenti finché le cuffie restano connesse
            if (!wasConnected) aacpFailures++
            if (aacpFailures <= 6) {
                val delay = longArrayOf(3_000, 5_000, 10_000, 20_000, 40_000, 60_000, 90_000)[aacpFailures]
                handler.postDelayed({
                    if (PodsRepository.connected && aacp?.connected != true) {
                        lastAacpAttempt = 0L
                        refreshConnection()
                    }
                }, delay)
            }
        }
        PodsRepository.changed()
        updateNotification()
        updateScanning()
    }

    private fun onAacpPacket(p: ByteArray) {
        if (p.size < 6 || p[0].toInt() != 0x04 || p[2].toInt() != 0x04) return
        fun u(i: Int) = if (i < p.size) p[i].toInt() and 0xFF else -1
        when (u(4)) {
            0x04 -> { // Batteria precisa
                val count = u(6)
                var i = 7
                repeat(count) {
                    if (i + 3 >= p.size) return@repeat
                    val comp = u(i)
                    val level = u(i + 2)
                    val st = u(i + 3)
                    val value = if (st == 0x04 || level !in 0..100) null else level
                    val charging = st == 0x01
                    when (comp) {
                        0x04 -> { PodsRepository.preciseLeft = value; PodsRepository.preciseLeftCharging = charging }
                        0x02 -> { PodsRepository.preciseRight = value; PodsRepository.preciseRightCharging = charging }
                        0x08 -> { PodsRepository.preciseCase = value; PodsRepository.preciseCaseCharging = charging }
                    }
                    i += 5
                }
                PodsRepository.preciseCase?.let {
                    prefs.lastCaseBattery = it
                    prefs.lastCaseTime = System.currentTimeMillis()
                }
                if (PodsRepository.connected) {
                    checkPod("sinistra", PodsRepository.preciseLeft, PodsRepository.preciseLeftCharging, 101, precise = true)
                    checkPod("destra", PodsRepository.preciseRight, PodsRepository.preciseRightCharging, 102, precise = true)
                }
                PodsRepository.changed()
                updateNotification()
            }
            0x2B, 0x0F, 0x4B -> {}
            0x06 -> { // Rilevamento orecchio: 00 = nell'orecchio, 01 = fuori, 02 = custodia
                if (p.size < 8) return
                val count = (if (u(6) == 0) 1 else 0) + (if (u(7) == 0) 1 else 0)
                if (PodsRepository.connected && count != stableEarCount) {
                    PodsRepository.log("Orecchio (diretto): $count")
                    candidateCount = count
                    commitCandidate(force = true)
                }
            }
            0x09 -> { // Stato dei controlli
                val id = u(6)
                val v = u(7)
                PodsRepository.log("Ricevuto: 0x%02X = %d".format(id, v))
                lastControlRx[id] = System.currentTimeMillis()
                when (id) {
                    AacpClient.ID_LISTENING_MODE -> PodsRepository.listeningMode = v
                    AacpClient.ID_CONVERSATION_AWARENESS -> PodsRepository.conversationAwareness = v == 1
                    AacpClient.ID_PERSONALIZED_VOLUME -> PodsRepository.personalizedVolume = v == 1
                    AacpClient.ID_CASE_SOUNDS -> PodsRepository.caseSounds = v == 1
                }
                PodsRepository.changed()
            }
            else -> {
                if (seenOpcodes.add(u(4))) {
                    val hex = p.take(16).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
                    PodsRepository.log("Pacchetto: $hex")
                }
            }
        }
    }

    // ---------- Pausa automatica ----------

    private fun resetEarState() {
        stableEarCount = -1
        candidateCount = -1
        pausedByUs = false
        handler.removeCallbacks(confirmEar)
    }

    private var candidateCount = -1
    private var candidateSince = 0L
    private val confirmEar = Runnable { commitCandidate(force = true) }

    private fun handleEar(st: PodsStatus) {
        val count = st.podsInEar
        if (count == stableEarCount) {
            if (candidateCount != -1) PodsRepository.log("Lettura $candidateCount scartata (torna $count)")
            candidateCount = -1
            handler.removeCallbacks(confirmEar)
            return
        }
        if (count != candidateCount) {
            candidateCount = count
            candidateSince = st.timestamp
            PodsRepository.log("Lettura: $count in orecchio [${st.rawHex.substring(15, 17)}]")
            handler.removeCallbacks(confirmEar)
            handler.postDelayed(confirmEar, 700)
            return
        }
        commitCandidate(force = false)
    }

    private fun commitCandidate(force: Boolean) {
        val count = candidateCount
        if (count < 0) return
        if (!force && System.currentTimeMillis() - candidateSince < 600) return
        handler.removeCallbacks(confirmEar)
        candidateCount = -1

        val prev = stableEarCount
        stableEarCount = count
        PodsRepository.musicActive = audio.isMusicActive
        PodsRepository.log("Confermato: $count in orecchio (prima: ${if (prev < 0) "?" else prev})")
        if (prev < 0) return

        val inCall = audio.mode == AudioManager.MODE_IN_CALL ||
            audio.mode == AudioManager.MODE_IN_COMMUNICATION

        if (count < prev) {
            val shouldPause = if (prefs.pauseOnOnePod) true else count == 0
            if (prefs.autoPause && shouldPause && inCall) {
                PodsRepository.log("In chiamata: niente pausa")
            } else if (prefs.autoPause && shouldPause && PodsRepository.musicActive) {
                PodsRepository.log("Pausa inviata")
                sendMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
                if (!pausedByUs) earCountBeforePause = prev
                pausedByUs = true
            }
        } else {
            val shouldResume = if (prefs.pauseOnOnePod) count >= minOf(earCountBeforePause, 2) else count > 0
            if (pausedByUs && shouldResume) {
                if (prefs.autoResume) {
                    PodsRepository.log("Ripresa inviata")
                    sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                }
                pausedByUs = false
            }
        }
    }

    private fun sendMediaKey(code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    // ---------- Avviso batteria scarica ----------

    private fun checkBattery(s: PodsStatus) {
        if (!prefs.lowBatteryAlert) return
        checkPod("sinistra", s.left, s.leftCharging, 101)
        checkPod("destra", s.right, s.rightCharging, 102)
    }

    private val lowStreak = mutableMapOf<String, Int>()

    @SuppressLint("MissingPermission")
    private fun checkPod(side: String, level: Int?, charging: Boolean, id: Int, precise: Boolean = false) {
        if (level == null) return
        if (charging || level > LOW_BATTERY + 10) {
            lowStreak[side] = 0
            if (lowBatteryAlerted.remove(side)) nm.cancel(id)
            return
        }
        if (level > LOW_BATTERY) {
            lowStreak[side] = 0
            return
        }
        // Le letture Bluetooth a distanza possono sbagliare: servono 3 letture basse di fila
        val streak = (lowStreak[side] ?: 0) + 1
        lowStreak[side] = streak
        if (!precise && streak < 3) return
        if (lowBatteryAlerted.add(side)) {
            val n = NotificationCompat.Builder(this, CH_ALERT)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Batteria scarica")
                .setContentText("AirPod $side al $level%")
                .setAutoCancel(true)
                .build()
            try {
                nm.notify(id, n)
            } catch (_: Exception) {
            }
        }
    }
}
