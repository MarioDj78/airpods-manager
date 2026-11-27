package it.mariodelucia.podsmanager

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import it.mariodelucia.podsmanager.databinding.ActivityMainBinding
import it.mariodelucia.podsmanager.databinding.ItemPodBinding
import java.util.Date

class MainActivity : AppCompatActivity() {

    companion object {
        private val COLOR_GOOD = Color.parseColor("#FF34D399")
        private val COLOR_MID = Color.parseColor("#FFFBBF24")
        private val COLOR_LOW = Color.parseColor("#FFF87171")
        private val COLOR_ACCENT = Color.parseColor("#FFC4B5FD")
    }

    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: Prefs
    private val listener: () -> Unit = { render() }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (Perms.hasBluetooth(this)) PodsService.start(this)
            render()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        prefs = Prefs(this)

        b.left.label.text = getString(R.string.left)
        b.right.label.text = getString(R.string.right)
        b.caseView.label.text = getString(R.string.case_label)
        b.caseView.icon.setImageResource(R.drawable.ic_case)
        b.right.icon.scaleX = -1f   // auricolare destro = sinistro specchiato

        b.btnDiagnostics.setOnClickListener {
            val show = b.tvDebug.visibility != View.VISIBLE
            b.tvDebug.visibility = if (show) View.VISIBLE else View.GONE
            b.btnDiagnostics.text = getString(if (show) R.string.diagnostics_hide else R.string.diagnostics_show)
        }

        b.swAutoPause.isChecked = prefs.autoPause
        b.swOnePod.isChecked = prefs.pauseOnOnePod
        b.swAutoResume.isChecked = prefs.autoResume
        b.swLowBattery.isChecked = prefs.lowBatteryAlert
        b.swBoot.isChecked = prefs.startOnBoot

        b.swAutoPause.setOnCheckedChangeListener { _, v -> prefs.autoPause = v; render() }
        b.swOnePod.setOnCheckedChangeListener { _, v -> prefs.pauseOnOnePod = v }
        b.swAutoResume.setOnCheckedChangeListener { _, v -> prefs.autoResume = v }
        b.swLowBattery.setOnCheckedChangeListener { _, v -> prefs.lowBatteryAlert = v }
        b.swBoot.setOnCheckedChangeListener { _, v -> prefs.startOnBoot = v }

        b.btnPermissions.setOnClickListener { permLauncher.launch(Perms.all()) }
        b.btnBattery.setOnClickListener { requestIgnoreBatteryOptimizations() }
        b.btnBluetooth.setOnClickListener {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }

        if (Perms.hasBluetooth(this)) {
            PodsService.start(this)
        } else {
            permLauncher.launch(Perms.all())
        }
    }

    override fun onStart() {
        super.onStart()
        PodsRepository.addListener(listener)
        if (Perms.hasBluetooth(this)) PodsService.start(this)
        render()
    }

    override fun onStop() {
        PodsRepository.removeListener(listener)
        super.onStop()
    }

    private fun render() {
        val s = PodsRepository.status
        val connected = PodsRepository.connected

        b.tvModel.text = s?.modelName ?: getString(R.string.not_detected)
        b.tvConnection.text = if (connected) {
            "Connesse" + (PodsRepository.deviceName?.let { " · $it" } ?: "")
        } else {
            getString(R.string.not_connected)
        }
        b.dotConnection.background.mutate().setTint(
            if (connected) COLOR_GOOD else Color.parseColor("#66FFFFFF")
        )
        b.tvHint.visibility = if (s == null) View.VISIBLE else View.GONE

        bindPod(b.left, s?.left, s?.leftCharging == true, s?.leftInEar == true, true)
        bindPod(b.right, s?.right, s?.rightCharging == true, s?.rightInEar == true, true)
        val liveCase = s?.caseBattery
        val lastCase = PodsRepository.lastCaseBattery
        bindPod(b.caseView, liveCase ?: lastCase, s?.caseCharging == true, false, false)
        if (liveCase == null) b.caseView.icon.alpha = 0.55f
        if (liveCase == null && lastCase != null) {
            val time = DateFormat.getTimeFormat(this).format(Date(PodsRepository.lastCaseTime))
            val day = if (DateUtils.isToday(PodsRepository.lastCaseTime)) time
            else DateFormat.getDateFormat(this).format(Date(PodsRepository.lastCaseTime)) + " " + time
            b.caseView.state.text = getString(R.string.case_last, day)
        } else if (liveCase == null) {
            b.caseView.state.text = getString(R.string.case_hint)
        }

        b.cardPermissions.visibility = if (Perms.hasBluetooth(this)) View.GONE else View.VISIBLE

        val pm = getSystemService(PowerManager::class.java)
        b.btnBattery.visibility =
            if (pm.isIgnoringBatteryOptimizations(packageName)) View.GONE else View.VISIBLE

        b.tvDebug.text = buildString {
            append("Pacchetti ricevuti: ${PodsRepository.packetCount}\n")
            append("Connessione: ${PodsRepository.connectionSource}\n")
            if (s != null) {
                append("Dati: ${s.rawHex}\n")
                append("Segnale: ${s.rssi} dBm · modello 0x%04X\n".format(s.modelId))
                append("In-ear: sx=${s.leftInEar} dx=${s.rightInEar}\n")
            }
            append("\n")
            append(PodsRepository.eventsText())
        }

        b.swOnePod.isEnabled = prefs.autoPause
        b.swAutoResume.isEnabled = prefs.autoPause
    }

    private fun levelColor(level: Int?): Int = when {
        level == null -> Color.parseColor("#33FFFFFF")
        level <= 20 -> COLOR_LOW
        level < 50 -> COLOR_MID
        else -> COLOR_GOOD
    }

    private fun bindPod(v: ItemPodBinding, level: Int?, charging: Boolean, inEar: Boolean, isPod: Boolean) {
        v.percent.text = level?.let { "$it%" } ?: "--"
        v.progress.setIndicatorColor(levelColor(level))
        v.progress.setProgressCompat(level ?: 0, true)
        // Cuffia in uso: piena; fuori dall'orecchio o assente: attenuata
        v.icon.alpha = when {
            level == null -> 0.3f
            !isPod || inEar || charging -> 1f
            else -> 0.55f
        }
        v.state.setTextColor(
            if (isPod && inEar) COLOR_ACCENT else Color.parseColor("#B3FFFFFF")
        )
        v.state.text = when {
            level == null -> getString(R.string.unavailable)
            charging -> getString(R.string.charging)
            isPod && inEar -> getString(R.string.in_ear)
            isPod -> getString(R.string.out_of_ear)
            else -> ""
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
