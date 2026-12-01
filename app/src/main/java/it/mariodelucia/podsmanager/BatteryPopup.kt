package it.mariodelucia.podsmanager

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import it.mariodelucia.podsmanager.databinding.ItemPopupPodBinding
import it.mariodelucia.podsmanager.databinding.PopupBatteryBinding

/**
 * Popup animato che sale dal basso sopra qualsiasi app (permesso "Mostra sopra altre app").
 * Si chiude da solo dopo qualche secondo, trascinandolo in basso o toccandolo (apre l'app).
 */
object BatteryPopup {
    private const val SHOW_MS = 6_000L
    private const val COOLDOWN_MS = 30_000L

    private val handler = Handler(Looper.getMainLooper())
    private var binding: PopupBatteryBinding? = null
    private var wm: WindowManager? = null
    private var lastShown = 0L
    private val bobbers = mutableListOf<ObjectAnimator>()
    private val shown = mutableMapOf<String, Int?>()
    private val dismissRunnable = Runnable { dismiss() }
    private val listener: () -> Unit = { handler.post { update(firstTime = false) } }

    fun canShow(ctx: Context) = Settings.canDrawOverlays(ctx)

    @SuppressLint("ClickableViewAccessibility")
    fun show(ctx: Context, force: Boolean = false) {
        if (!canShow(ctx)) return
        if (binding != null) {
            restartTimer()
            return
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastShown < COOLDOWN_MS) return
        lastShown = now

        val app = ctx.applicationContext
        val themed = ContextThemeWrapper(app, R.style.Theme_PodsManager)
        val b = PopupBatteryBinding.inflate(LayoutInflater.from(themed))
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM }

        // Tiene il popup sopra la barra di navigazione (schermi edge-to-edge)
        val basePad = b.root.paddingBottom
        b.root.setOnApplyWindowInsetsListener { v, insets ->
            val nav = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets)
                .getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, basePad + nav)
            insets
        }

        val manager = app.getSystemService(WindowManager::class.java)
        try {
            manager.addView(b.root, lp)
        } catch (_: Exception) {
            return
        }
        binding = b
        wm = manager
        shown.clear()

        b.popLeft.label.text = app.getString(R.string.left)
        b.popRight.label.text = app.getString(R.string.right)
        b.popCase.label.text = app.getString(R.string.case_label)
        b.popRight.icon.scaleX = -1f
        b.popCase.icon.setImageResource(R.drawable.ic_case)

        // Entrata: scorre su dal basso con un leggero rimbalzo
        val d = app.resources.displayMetrics.density
        b.card.translationY = 500 * d
        b.card.alpha = 0f
        b.card.animate().translationY(0f).alpha(1f)
            .setInterpolator(OvershootInterpolator(0.9f)).setDuration(600).start()

        // Le cuffie fluttuano leggermente, sfasate tra loro
        listOf(b.popLeft.icon, b.popRight.icon, b.popCase.icon).forEachIndexed { i, icon ->
            bobbers += ObjectAnimator.ofFloat(icon, "translationY", -3 * d, 3 * d).apply {
                duration = 1600L + i * 200
                startDelay = i * 250L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = 3
                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                start()
            }
        }

        // Trascina in basso per chiudere, tocca per aprire l'app
        var downY = 0f
        var moved = false
        b.card.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY
                    moved = false
                    handler.removeCallbacks(dismissRunnable)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (e.rawY - downY).coerceAtLeast(0f)
                    if (dy > 8 * d) moved = true
                    v.translationY = dy
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = e.rawY - downY
                    when {
                        dy > 70 * d -> dismiss()
                        !moved -> {
                            app.startActivity(
                                Intent(app, MainActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            )
                            dismiss()
                        }
                        else -> {
                            v.animate().translationY(0f).setInterpolator(OvershootInterpolator()).setDuration(300).start()
                            restartTimer()
                        }
                    }
                }
            }
            true
        }

        PodsRepository.addListener(listener)
        update(firstTime = true)
        restartTimer()
    }

    private fun restartTimer() {
        handler.removeCallbacks(dismissRunnable)
        handler.postDelayed(dismissRunnable, SHOW_MS)
    }

    private fun caseLevel(): Int? =
        PodsRepository.preciseCase ?: PodsRepository.status?.caseBattery ?: PodsRepository.lastCaseBattery

    private fun update(firstTime: Boolean) {
        val b = binding ?: return
        val s = PodsRepository.status
        b.popTitle.text = s?.modelName ?: PodsRepository.deviceName ?: "AirPods"
        b.popSubtitle.text = when {
            PodsRepository.connected -> "●  Connesse"
            else -> "●  Custodia aperta"
        }
        bindPod("L", b.popLeft, PodsRepository.leftLevel(), PodsRepository.leftCharging(), if (firstTime) 250 else 0)
        bindPod("R", b.popRight, PodsRepository.rightLevel(), PodsRepository.rightCharging(), if (firstTime) 420 else 0)
        val caseCharging = if (PodsRepository.preciseCase != null) PodsRepository.preciseCaseCharging else s?.caseCharging == true
        bindPod("C", b.popCase, caseLevel(), caseCharging, if (firstTime) 590 else 0)
    }

    private fun bindPod(key: String, v: ItemPopupPodBinding, level: Int?, charging: Boolean, delay: Long) {
        val prev = shown[key]
        if (shown.containsKey(key) && prev == level) return
        shown[key] = level
        val color = when {
            level == null -> Color.parseColor("#33FFFFFF")
            level <= 20 -> Color.parseColor("#F87171")
            level < 50 -> Color.parseColor("#FBBF24")
            else -> Color.parseColor("#34D399")
        }
        v.ring.setLevel(level, color, charging, delay)
        v.icon.alpha = if (level == null) 0.35f else 1f
        if (level == null) {
            v.percent.text = "--"
            return
        }
        // Le percentuali "contano" fino al valore
        ValueAnimator.ofInt(prev ?: 0, level).apply {
            duration = 1000
            startDelay = delay
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                v.percent.text = "${it.animatedValue}%" + if (charging) " ⚡" else ""
            }
            start()
        }
    }

    fun dismiss() {
        val b = binding ?: return
        handler.removeCallbacks(dismissRunnable)
        PodsRepository.removeListener(listener)
        val d = b.root.resources.displayMetrics.density
        b.card.animate().translationY(500 * d).alpha(0f)
            .setInterpolator(AccelerateInterpolator()).setDuration(300)
            .withEndAction {
                bobbers.forEach { it.cancel() }
                bobbers.clear()
                listOf(b.popLeft.ring, b.popRight.ring, b.popCase.ring).forEach { it.stop() }
                try {
                    wm?.removeView(b.root)
                } catch (_: Exception) {
                }
                binding = null
            }.start()
    }
}
