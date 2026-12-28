package com.oneuivolume.panel

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat

class VolumeAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: VolumeAccessibilityService? = null
    }

    private lateinit var prefs: Prefs
    private lateinit var wm: WindowManager
    private lateinit var audio: AudioManager
    private lateinit var notifMgr: NotificationManager
    private lateinit var motion: MotionCueController
    private val handler = Handler(Looper.getMainLooper())

    // thread penulis volume dibuat saat dibutuhkan & dimatikan saat idle (hemat baterai)
    private var writerInstance: VolumeWriter? = null
    private val quitWriter = Runnable { writerInstance?.quit(); writerInstance = null }

    private var panel: VolumePanelView? = null
    private var warm: VolumePanelView? = null      // panel yang sudah disiapkan sebelumnya (tampil lebih mulus)
    private var warmPrimary = -1
    private var edge: View? = null
    private var touching = false
    private var bestMode: Display.Mode? = null

    private val hideRunnable = Runnable { dismissPanel() }
    private val prewarmRunnable = Runnable { prewarm() }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        val k = key ?: ""
        when {
            k.isEmpty() -> { setupEdge(); invalidateWarm(); motion.sync(); updateForeground() }   // reset semua
            k.startsWith("edge_") -> setupEdge()
            k.startsWith("motion_") -> { motion.sync(); if (k == "motion_enabled") updateForeground() }
            k == "keep_alive" -> updateForeground()
            k == "haptic" -> { setupEdge(); invalidateWarm() }
            k == "click_sound" -> { if (prefs.clickSound) Click.init(this); invalidateWarm() }
            else -> invalidateWarm()     // style, tema, warna, ukuran, sisi, dll
        }
    }

    /** Ringan: hanya memperbarui cache. UI diperbarui hanya kalau panel sedang tampil. */
    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            val intent = i ?: return
            when (intent.action) {
                "android.media.VOLUME_CHANGED_ACTION" -> {
                    val st = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
                    val v = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
                    if (st in 0..5 && v >= 0) AudioState.levels[st] = v
                    val p = panel ?: return
                    if (st >= 0 && v >= 0) p.updateStream(st, v)
                    p.refreshSoon(250)          // rekonsiliasi stream yang saling terhubung
                }
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                    AudioState.dnd = AudioState.readDnd(notifMgr)
                    panel?.applyState(true)
                }
                AudioManager.RINGER_MODE_CHANGED_ACTION -> {
                    val p = panel
                    if (p != null) p.refreshSoon(60) else reconcileAsync()
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        prefs = Prefs(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        audio = getSystemService(AUDIO_SERVICE) as AudioManager
        notifMgr = getSystemService(NotificationManager::class.java)
        motion = MotionCueController(this, prefs, wm)
        AudioState.init(audio, notifMgr)
        if (prefs.clickSound) Click.init(this)
        computeBestMode()
        prefs.sp.registerOnSharedPreferenceChangeListener(prefListener)
        val f = IntentFilter().apply {
            addAction("android.media.VOLUME_CHANGED_ACTION")
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        }
        ContextCompat.registerReceiver(this, volumeReceiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        setupEdge()
        updateForeground()
        motion.sync()
        schedulePrewarm(300)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    // ---------- penulis volume (lazy) ----------
    private fun writer(): VolumeWriter {
        handler.removeCallbacks(quitWriter)
        return writerInstance ?: VolumeWriter(audio) { s, res, req ->
            if (s in 0..5) AudioState.levels[s] = res
            panel?.onWriteResult(s, res, req)
        }.also { writerInstance = it }
    }

    private fun scheduleWriterQuit() {
        handler.removeCallbacks(quitWriter)
        handler.postDelayed(quitWriter, 8000)
    }

    /** Baca level terbaru di thread lain, lalu terapkan di UI (thread UI tidak pernah menunggu sistem audio). */
    private fun reconcileAsync() {
        writer().runBg {
            val lv = IntArray(6) { audio.getStreamVolume(it) }
            val d = AudioState.readDnd(notifMgr)
            handler.post {
                for (i in 0..5) AudioState.levels[i] = lv[i]
                AudioState.dnd = d
                panel?.applyState(true)
            }
        }
        if (panel == null) scheduleWriterQuit()
    }

    // ---------- tombol volume fisik ----------
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!::prefs.isInitialized || !prefs.interceptKeys) return false
        val dir = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> AudioManager.ADJUST_RAISE
            KeyEvent.KEYCODE_VOLUME_DOWN -> AudioManager.ADJUST_LOWER
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            val s = resolvePrimary()
            val lvl = VolumeOps.step(audio, s, dir)
            if (s in 0..5) AudioState.levels[s] = lvl
            val p = panel
            if (p != null && !p.isLeaving) { p.updateStream(s, lvl); scheduleHide() }
            else showPanel(s)
        }
        return true   // sudah kita tangani, panel bawaan sistem tidak muncul
    }

    private fun resolvePrimary(): Int {
        val p = prefs.primary
        if (p in 1..Streams.all.size) return Streams.all[p - 1].stream
        return if (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION)
            AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
    }

    // ---------- panel ----------
    private fun buildPanel(primary: Int) =
        VolumePanelView(this, Streams.ordered(primary), prefs.panelSide == 1, prefs) { s, v -> writer().request(s, v) }

    private fun prewarm() {
        if (!::prefs.isInitialized || panel != null) return
        val p = resolvePrimary()
        warm = buildPanel(p)
        warmPrimary = p
    }

    private fun schedulePrewarm(delayMs: Long = 700) {
        handler.removeCallbacks(prewarmRunnable)
        handler.postDelayed(prewarmRunnable, delayMs)
    }

    private fun invalidateWarm() {
        warm = null; warmPrimary = -1
        if (panel == null) schedulePrewarm(400)
    }

    fun showPanel(primary: Int = resolvePrimary()) {
        val existing = panel
        if (existing != null) {
            if (existing.isLeaving) existing.cancelLeave()   // jangan hapus paksa, balikkan animasinya
            existing.applyState(true)
            existing.refreshSoon(120)
            scheduleHide(); return
        }
        handler.removeCallbacks(prewarmRunnable)
        handler.removeCallbacks(quitWriter)
        val view = warm?.takeIf { warmPrimary == primary } ?: buildPanel(primary)
        warm = null; warmPrimary = -1

        view.onActivity = { scheduleHide() }
        view.onTouching = { t ->
            touching = t
            if (t) handler.removeCallbacks(hideRunnable) else scheduleHide()
        }
        view.onDismissRequest = { dismissPanel() }
        view.onReconcile = { reconcileAsync() }

        val lp = WindowManager.LayoutParams(
            view.panelWidth, view.panelHeight,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = (if (prefs.panelSide == 1) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
            val maxOff = ((resources.displayMetrics.heightPixels - view.panelHeight) / 2).coerceAtLeast(0)
            y = (prefs.panelOffsetPct / 100f * resources.displayMetrics.heightPixels).toInt().coerceIn(-maxOff, maxOff)
            windowAnimations = R.style.NoWindowAnim
        }
        applyHighRefresh(lp)
        view.applyState(false)          // dari cache: tidak ada panggilan binder di jalur ini

        // Animasi baru dimulai setelah frame pertama selesai digambar -> tidak patah di awal
        view.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                view.viewTreeObserver.removeOnPreDrawListener(this)
                view.post {
                    if (panel === view && !view.isLeaving) {
                        view.animateIn()
                        view.refreshSoon(180)       // koreksi level di thread lain
                    }
                }
                return true
            }
        })
        try { wm.addView(view, lp) } catch (e: Exception) { return }
        panel = view
        scheduleHide()
    }

    /** Tampilkan ulang panel dari awal (pratinjau style / tema / warna / ukuran). */
    fun previewPanel() {
        if (!::prefs.isInitialized) return
        removePanelNow()
        warm = null; warmPrimary = -1
        showPanel(resolvePrimary())
    }

    private fun computeBestMode() {
        @Suppress("DEPRECATION")
        bestMode = try {
            val d = wm.defaultDisplay
            val cur = d.mode
            d.supportedModes
                .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
                .maxByOrNull { it.refreshRate }
        } catch (e: Exception) { null }
    }

    /** Minta refresh rate tertinggi (90/120 Hz) hanya selama panel tampil. */
    private fun applyHighRefresh(lp: WindowManager.LayoutParams) {
        if (!prefs.highRefresh) return
        val m = bestMode ?: return
        lp.preferredDisplayModeId = m.modeId
        lp.preferredRefreshRate = m.refreshRate
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideRunnable)
        if (!touching) handler.postDelayed(hideRunnable, prefs.timeoutSec * 1000L)
    }

    private fun dismissPanel() {
        val p = panel ?: return
        handler.removeCallbacks(hideRunnable)
        p.animateOut { if (panel === p) removePanelNow() }
    }

    private fun removePanelNow() {
        handler.removeCallbacks(hideRunnable)
        touching = false
        panel?.let { try { wm.removeView(it) } catch (e: Exception) { } }
        panel = null
        schedulePrewarm()
        scheduleWriterQuit()
    }

    // ---------- geser dari tepi ----------
    private fun setupEdge() {
        if (!::prefs.isInitialized) return
        edge?.let { try { wm.removeView(it) } catch (e: Exception) { } }
        edge = null
        if (!prefs.edgeEnabled) return

        val dm = resources.displayMetrics
        val w = dp(prefs.edgeWidthDp)
        val h = (dm.heightPixels * prefs.edgeHeightPct / 100f).toInt()
        val fromRight = prefs.edgeSide == 1
        val v = EdgeView(this, fromRight, dp(prefs.edgeDistanceDp), prefs.haptic) {
            showPanel(resolvePrimary())
        }
        if (prefs.edgeVisible) v.setBackgroundColor(0x663E91FF)
        if (Build.VERSION.SDK_INT >= 29) {
            v.addOnLayoutChangeListener { view, l, t, r, b, _, _, _, _ ->
                view.systemGestureExclusionRects = listOf(Rect(0, 0, r - l, b - t))
            }
        }
        val lp = WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or (if (fromRight) Gravity.END else Gravity.START)
            y = ((dm.heightPixels - h) * prefs.edgePosPct / 100f).toInt()
            windowAnimations = R.style.NoWindowAnim
        }
        try { wm.addView(v, lp); edge = v } catch (e: Exception) { }
    }

    // ---------- notifikasi penjaga (foreground) ----------
    private val channelId = "oneui_volume_keepalive"
    private val notifId = 1001

    private fun updateForeground() {
        if (!::prefs.isInitialized) return
        if (prefs.keepAlive) startKeepAlive() else stopKeepAlive()
    }

    private fun startKeepAlive() {
        notifMgr.createNotificationChannel(
            NotificationChannel(channelId, "Layanan panel volume", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                description = "Menjaga panel volume tetap hidup selama aksesibilitas aktif"
            }
        )
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = if (prefs.motionEnabled) "Anti Mabok aktif • panel volume siap"
        else "Panel volume siap dipakai. Ketuk untuk pengaturan."
        val n = Notification.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_stat_volume)
            .setContentTitle("One UI Volume aktif")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(notifId, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(notifId, n)
        } catch (e: Exception) { }
    }

    private fun stopKeepAlive() {
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Exception) { }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::prefs.isInitialized) return
        computeBestMode()
        removePanelNow()
        warm = null; warmPrimary = -1
        setupEdge()
        motion.onConfigChanged()
    }

    private fun cleanup() {
        stopKeepAlive()
        if (!::prefs.isInitialized) return
        handler.removeCallbacks(prewarmRunnable)
        handler.removeCallbacks(quitWriter)
        if (::motion.isInitialized) motion.stop(true)
        writerInstance?.quit(); writerInstance = null
        removePanelNow()
        handler.removeCallbacks(prewarmRunnable)
        warm = null
        edge?.let { try { wm.removeView(it) } catch (e: Exception) { } }
        edge = null
        prefs.sp.unregisterOnSharedPreferenceChangeListener(prefListener)
        try { unregisterReceiver(volumeReceiver) } catch (e: Exception) { }
        Click.release()
        instance = null
    }

    override fun onUnbind(intent: Intent?): Boolean { cleanup(); return super.onUnbind(intent) }
    override fun onDestroy() { cleanup(); super.onDestroy() }
}
