package it.mariodelucia.podsmanager

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import it.mariodelucia.podsmanager.databinding.ActivityFindBinding
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.TilesOverlay
import java.util.Date
import java.util.Locale

class FindActivity : AppCompatActivity() {

    private lateinit var b: ActivityFindBinding
    private lateinit var prefs: Prefs
    private val handler = Handler(Looper.getMainLooper())
    private var smoothRssi: Float? = null
    private val listener: () -> Unit = { runOnUiThread { render() } }
    private val ticker = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1_000)
        }
    }

    private val locLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasLocation()) {
                prefs.saveLocation = true
                PodsService.saveLocationNow(this)
                Toast.makeText(this, "Posizione memorizzata a ogni disconnessione", Toast.LENGTH_SHORT).show()
            }
            renderPlace()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().userAgentValue = packageName
        Configuration.getInstance().osmdroidBasePath = cacheDir
        Configuration.getInstance().osmdroidTileCache = java.io.File(cacheDir, "tiles")
        b = ActivityFindBinding.inflate(layoutInflater)
        setContentView(b.root)
        prefs = Prefs(this)

        b.btnPlay.setOnClickListener {
            if (FindSound.playing) {
                FindSound.stop()
                b.btnPlay.text = getString(R.string.find_play)
                return@setOnClickListener
            }
            if (!PodsRepository.connected) {
                Toast.makeText(this, R.string.find_not_connected, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val side = when (b.toggleSide.checkedButtonId) {
                R.id.btnSideLeft -> FindSound.LEFT
                R.id.btnSideRight -> FindSound.RIGHT
                else -> FindSound.BOTH
            }
            b.btnPlay.text = getString(R.string.find_stop)
            FindSound.play(this, side) {
                runOnUiThread { b.btnPlay.text = getString(R.string.find_play) }
            }
        }
        setupMap()
        b.btnMap.setOnClickListener { openMaps(directions = true) }
        b.btnOpenMaps.setOnClickListener { openMaps(directions = false) }
        b.btnLocPerm.setOnClickListener {
            locLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    override fun onStart() {
        super.onStart()
        // Ricerca Bluetooth al massimo solo finché questa schermata è aperta
        PodsRepository.findMode = true
        PodsService.start(this)
        PodsRepository.addListener(listener)
        handler.post(ticker)
        renderPlace()
    }

    override fun onStop() {
        PodsRepository.findMode = false
        PodsService.start(this)
        PodsRepository.removeListener(listener)
        handler.removeCallbacks(ticker)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        b.map.onResume()
    }

    override fun onPause() {
        b.map.onPause()
        super.onPause()
    }

    private fun setupMap() {
        val m = b.map
        m.setTileSource(TileSourceFactory.MAPNIK)
        m.setMultiTouchControls(true)
        m.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        m.overlayManager.tilesOverlay.setColorFilter(TilesOverlay.INVERT_COLORS) // mappa scura
        m.clipToOutline = true
        m.controller.setZoom(17.0)
        // La mappa dentro lo scroll: il trascinamento muove la mappa, non la pagina
        m.setOnTouchListener { v, _ ->
            v.parent.requestDisallowInterceptTouchEvent(true)
            false
        }
        b.mapFrame.clipToOutline = true
    }

    private fun showOnMap(lat: Double, lon: Double, acc: Float) {
        val m = b.map
        val p = GeoPoint(lat, lon)
        m.overlays.clear()
        if (acc > 0) {
            val circle = Polygon(m).apply {
                points = Polygon.pointsAsCircle(p, acc.toDouble().coerceAtLeast(10.0))
                fillPaint.color = Color.argb(50, 52, 211, 153)
                outlinePaint.color = Color.argb(160, 52, 211, 153)
                outlinePaint.strokeWidth = 3f
                setOnClickListener { _, _, _ -> false }
            }
            m.overlays.add(circle)
        }
        val marker = Marker(m).apply {
            position = p
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            icon = ContextCompat.getDrawable(this@FindActivity, R.drawable.ic_pin)
            title = "AirPods"
        }
        m.overlays.add(marker)
        // Zoom in base alla precisione
        val zoom = when {
            acc < 30 -> 18.5
            acc < 100 -> 17.0
            acc < 500 -> 15.5
            else -> 14.0
        }
        m.controller.setZoom(zoom)
        m.controller.setCenter(p)
        m.invalidate()
    }

    override fun onDestroy() {
        FindSound.stop()
        super.onDestroy()
    }

    private fun hasLocation() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun render() {
        val s = PodsRepository.status
        val fresh = s != null && System.currentTimeMillis() - s.timestamp < 8_000
        if (s != null) b.tvFindTitle.text = s.modelName
        if (!fresh) {
            smoothRssi = null
            b.radar.proximity = null
            b.tvDistance.text = "Nessun segnale"
            b.tvSignal.text = getString(R.string.find_no_signal)
            return
        }
        val r = s!!.rssi.toFloat()
        smoothRssi = smoothRssi?.let { it * 0.7f + r * 0.3f } ?: r
        val v = smoothRssi!!
        // -40 dBm = attaccato, -95 dBm = molto lontano
        val p = ((v + 95f) / 55f).coerceIn(0f, 1f)
        val (label, color) = when {
            v > -50 -> "Proprio qui" to Color.parseColor("#34D399")
            v > -62 -> "Molto vicino" to Color.parseColor("#34D399")
            v > -74 -> "Vicino" to Color.parseColor("#FBBF24")
            else -> "Lontano" to Color.parseColor("#F87171")
        }
        b.radar.color = color
        b.radar.proximity = p
        b.tvDistance.text = label
        b.tvDistance.setTextColor(color)
        val where = when {
            s.leftInEar || s.rightInEar -> "una cuffia è indossata"
            s.caseBattery != null -> "in custodia o vicino alla custodia"
            else -> "fuori dalla custodia"
        }
        b.tvSignal.text = "Segnale ${v.toInt()} dBm · $where\nMuoviti per la stanza: il punto si avvicina al centro quando sei più vicino."
    }

    private fun renderPlace() {
        val lat = prefs.lastLat
        val time = prefs.lastLocTime
        b.btnLocPerm.visibility = if (hasLocation() && prefs.saveLocation) View.GONE else View.VISIBLE
        if (lat == null || time == 0L) {
            b.tvLastPlace.text = getString(R.string.find_no_place)
            b.tvMapEmpty.visibility = View.VISIBLE
            for (btn in listOf(b.btnMap, b.btnOpenMaps)) {
                btn.isEnabled = false
                btn.alpha = 0.4f
            }
            return
        }
        b.tvMapEmpty.visibility = View.GONE
        showOnMap(lat, prefs.lastLon ?: return, prefs.lastAcc)
        b.btnOpenMaps.isEnabled = true
        b.btnOpenMaps.alpha = 1f
        val d = Date(time)
        val when_ = DateFormat.getDateFormat(this).format(d) + " alle " + DateFormat.getTimeFormat(this).format(d)
        b.tvLastPlace.text = "Salvata il $when_\nPrecisione circa ${prefs.lastAcc.toInt()} m"
        b.btnMap.isEnabled = true
        b.btnMap.alpha = 1f
    }

    private fun openMaps(directions: Boolean) {
        val lat = prefs.lastLat ?: return
        val lon = prefs.lastLon ?: return
        val q = String.format(Locale.US, "%.6f,%.6f", lat, lon)
        val url = if (directions) {
            "https://www.google.com/maps/dir/?api=1&destination=$q&travelmode=walking"
        } else {
            "https://www.google.com/maps/search/?api=1&query=$q"
        }
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage("com.google.android.apps.maps")
        try {
            startActivity(i)
        } catch (_: Exception) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }
}
