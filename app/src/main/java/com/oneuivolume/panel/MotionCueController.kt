package com.oneuivolume.panel

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.Choreographer
import android.view.Gravity
import android.view.Surface
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Anti Mabok: titik di tepi layar bergerak mengikuti percepatan kendaraan (mirip Vehicle Motion Cues)
 * supaya mata & telinga bagian dalam "sepakat" -> mengurangi mabok saat lihat HP di kendaraan.
 *
 * Hemat baterai:
 *  - sensor hanya aktif saat fitur ON dan layar menyala
 *  - sensor melambat otomatis kalau HP diam / kendaraan jalan lurus
 *  - menggambar hanya saat ada gerakan (tidak ada loop saat diam)
 *  - hanya jendela tipis di tepi layar, bukan layar penuh
 */
class MotionCueController(
    private val svc: AccessibilityService,
    private val prefs: Prefs,
    private val wm: WindowManager
) : SensorEventListener {

    private val dm get() = svc.resources.displayMetrics
    private val sm = svc.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val cfg = MotionCueConfig()
    private val views = ArrayList<MotionCueView>()

    private var sensor: Sensor? = null
    private var linear = true
    private var running = false
    private var screenOn = true
    private var fast = false
    private var edgesBuilt = -1

    // filter & bias (kerangka layar: kanan / atas positif)
    private var fx = 0f; private var fy = 0f
    private var bx = 0f; private var by = 0f
    private var gx = 0f; private var gy = 0f          // perkiraan gravitasi (cadangan kalau tak ada sensor linear)
    // target & fisika pegas (px)
    private var tx = 0f; private var ty = 0f
    private var px = 0f; private var py = 0f
    private var vx = 0f; private var vy = 0f

    private var lastMotion = 0L
    private var frameScheduled = false
    private var lastFrame = 0L
    private var rot = 0
    private var rotAt = 0L

    private val frameCb = Choreographer.FrameCallback { t -> step(t) }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                Intent.ACTION_SCREEN_OFF -> pause()
                Intent.ACTION_SCREEN_ON -> resume()
            }
        }
    }

    // ---------------- kontrol ----------------
    fun sync() {
        if (!prefs.motionEnabled) { stop(false); return }
        cfg.load(prefs, dm.density)
        if (!running) {
            start()
        } else {
            if (edgesBuilt != cfg.edges) rebuildViews()
            if (screenOn) registerSensor(fast)
            for (v in views) v.invalidate()
        }
    }

    fun onConfigChanged() {
        rotAt = 0L
        if (running) rebuildViews()
    }

    private fun start() {
        var s = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        linear = s != null
        if (s == null) s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (s == null) {
            Toast.makeText(svc, "HP ini tidak punya sensor gerak", Toast.LENGTH_LONG).show()
            prefs.motionEnabled = false
            return
        }
        sensor = s
        running = true
        screenOn = (svc.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        resetState()
        buildViews()
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(svc, screenReceiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        lastMotion = SystemClock.elapsedRealtime()
        if (screenOn) registerSensor(true)
    }

    fun stop(immediate: Boolean) {
        if (!running) return
        running = false
        sm.unregisterListener(this)
        Choreographer.getInstance().removeFrameCallback(frameCb)
        frameScheduled = false
        try { svc.unregisterReceiver(screenReceiver) } catch (e: Exception) { }
        val old = ArrayList(views)
        views.clear()
        for (v in old) {
            if (immediate) {
                try { wm.removeView(v) } catch (e: Exception) { }
            } else {
                v.animate().alpha(0f).setDuration(200).withEndAction {
                    try { wm.removeView(v) } catch (e: Exception) { }
                }.start()
            }
        }
        resetState()
        edgesBuilt = -1
    }

    private fun pause() {
        screenOn = false
        sm.unregisterListener(this)
        Choreographer.getInstance().removeFrameCallback(frameCb)
        frameScheduled = false
    }

    private fun resume() {
        if (!running) return
        screenOn = true
        resetState()
        lastMotion = SystemClock.elapsedRealtime()
        registerSensor(true)
    }

    private fun resetState() {
        fx = 0f; fy = 0f; tx = 0f; ty = 0f; px = 0f; py = 0f; vx = 0f; vy = 0f
        lastFrame = 0L
        for (v in views) v.setOffset(0f, 0f)
    }

    private fun registerSensor(wantFast: Boolean) {
        val s = sensor ?: return
        sm.unregisterListener(this)
        fast = wantFast && !cfg.eco
        val period = if (fast) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_UI
        sm.registerListener(this, s, period)
    }

    // ---------------- jendela titik ----------------
    private fun rebuildViews() {
        val old = ArrayList(views)
        views.clear()
        for (v in old) { try { wm.removeView(v) } catch (e: Exception) { } }
        buildViews()
    }

    private fun buildViews() {
        edgesBuilt = cfg.edges
        val edges = if (cfg.edges == 1) intArrayOf(0, 1, 2, 3) else intArrayOf(0, 1)
        for (e in edges) addStrip(e)
    }

    private fun addStrip(edge: Int) {
        val density = dm.density
        val thick = (40f * density).toInt()
        val v = MotionCueView(svc, edge, cfg, 14f * density)
        val vertical = edge <= 1
        val lp = WindowManager.LayoutParams(
            if (vertical) thick else WindowManager.LayoutParams.MATCH_PARENT,
            if (vertical) WindowManager.LayoutParams.MATCH_PARENT else thick,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = when (edge) {
                0 -> Gravity.START or Gravity.TOP
                1 -> Gravity.END or Gravity.TOP
                2 -> Gravity.TOP or Gravity.START
                else -> Gravity.BOTTOM or Gravity.START
            }
            windowAnimations = R.style.NoWindowAnim
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        v.alpha = 0f
        try {
            wm.addView(v, lp)
            views.add(v)
            v.animate().alpha(1f).setDuration(280).start()
        } catch (e: Exception) { }
    }

    // ---------------- sensor ----------------
    @Suppress("DEPRECATION")
    private fun rotation(now: Long): Int {
        if (now - rotAt > 800) {
            rot = try { wm.defaultDisplay.rotation } catch (e: Exception) { 0 }
            rotAt = now
        }
        return rot
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        if (!running || !screenOn) return
        val now = SystemClock.elapsedRealtime()
        var ax = e.values[0]
        var ay = e.values[1]
        if (!linear) {                       // buang gravitasi sendiri
            gx += (ax - gx) * 0.04f
            gy += (ay - gy) * 0.04f
            ax -= gx; ay -= gy
        }
        // ke kerangka layar (kanan / atas positif)
        val sx: Float
        val sy: Float
        when (rotation(now)) {
            Surface.ROTATION_90 -> { sx = -ay; sy = ax }
            Surface.ROTATION_180 -> { sx = -ax; sy = -ay }
            Surface.ROTATION_270 -> { sx = ay; sy = -ax }
            else -> { sx = ax; sy = ay }
        }
        // penghalus ringan (responsif) + koreksi bias lambat
        fx += (sx - fx) * 0.45f
        fy += (sy - fy) * 0.45f
        bx += (fx - bx) * 0.0004f
        by += (fy - by) * 0.0004f
        var ux = fx - bx
        var uy = fy - by
        val mag = sqrt(ux * ux + uy * uy)
        if (mag < 0.08f) { ux = 0f; uy = 0f }          // zona mati: getaran kecil diabaikan

        val dir = if (cfg.invert) -1f else 1f
        val limit = 48f * dm.density
        // benda "diam" di dunia tampak bergeser berlawanan dengan percepatan kendaraan
        tx = (-ux * cfg.gain * dir).coerceIn(-limit, limit)
        ty = (uy * cfg.gain * dir).coerceIn(-limit, limit)

        if (mag > 0.3f) {
            lastMotion = now
            if (!fast && !cfg.eco) registerSensor(true)
        } else if (fast && now - lastMotion > 3000) {
            registerSensor(false)                      // diam: turunkan laju sensor
        }
        scheduleFrame()
    }

    private fun scheduleFrame() {
        if (frameScheduled || !running || !screenOn) return
        if (abs(tx - px) < 0.1f && abs(ty - py) < 0.1f && abs(vx) < 1f && abs(vy) < 1f) return
        frameScheduled = true
        lastFrame = 0L
        Choreographer.getInstance().postFrameCallback(frameCb)
    }

    private fun step(frameTimeNanos: Long) {
        frameScheduled = false
        if (!running || !screenOn) return
        val dt = if (lastFrame == 0L) 0.0167f
        else ((frameTimeNanos - lastFrame) / 1_000_000_000f).coerceIn(0.001f, 0.033f)
        lastFrame = frameTimeNanos

        val k = 240f
        val c = 28f
        vx += (k * (tx - px) - c * vx) * dt
        px += vx * dt
        vy += (k * (ty - py) - c * vy) * dt
        py += vy * dt

        for (i in views.indices) views[i].setOffset(px, py)

        val settled = abs(tx - px) < 0.15f && abs(ty - py) < 0.15f && abs(vx) < 1f && abs(vy) < 1f
        if (settled) {
            px = tx; py = ty; vx = 0f; vy = 0f
            for (i in views.indices) views[i].setOffset(px, py)
            lastFrame = 0L                              // berhenti menggambar sampai ada gerakan baru
        } else {
            frameScheduled = true
            Choreographer.getInstance().postFrameCallback(frameCb)
        }
    }
}
