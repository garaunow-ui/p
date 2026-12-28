package com.oneuivolume.panel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.abs

object MotionColors {
    val names = listOf("Putih", "Abu-abu", "Hitam", "Biru", "Hijau")
    private val colors = intArrayOf(
        0xFFFFFFFF.toInt(), 0xFFBDBDC4.toInt(), 0xFF111114.toInt(), 0xFF4DA3FF.toInt(), 0xFF4CD964.toInt()
    )
    fun get(i: Int): Int = colors[i.coerceIn(0, colors.size - 1)]
}

/** Konfigurasi bersama untuk semua tepi (dibaca saat menggambar, jadi bisa diubah langsung). */
class MotionCueConfig {
    var radiusPx = 10f
    var haloPx = 2f
    var count = 8
    var color = 0xFFFFFFFF.toInt()
    var halo = 0x66000000
    var alpha = 0.85f
    var gain = 10f              // px per (m/s^2)
    var edges = 0
    var eco = false
    var invert = false

    fun load(p: Prefs, density: Float) {
        radiusPx = 4.6f * density * (p.motionDotSize / 100f)
        haloPx = 1.3f * density
        count = p.motionDots.coerceIn(4, 14)
        color = MotionColors.get(p.motionColor)
        halo = if (ColorUtils.calculateLuminance(color) > 0.5) 0x66000000 else 0x66FFFFFF
        alpha = (p.motionAlpha / 100f).coerceIn(0.2f, 1f)
        gain = 5f * density * (p.motionSens / 100f)
        edges = p.motionEdges
        eco = p.motionEco
        invert = p.motionInvert
    }
}

/**
 * Satu tepi layar berisi deretan titik yang bergeser mengikuti percepatan kendaraan.
 * edge: 0 kiri, 1 kanan, 2 atas, 3 bawah. Tidak ada alokasi di onDraw.
 */
class MotionCueView(
    context: Context,
    private val edge: Int,
    private val cfg: MotionCueConfig,
    private val acrossMax: Float
) : View(context) {

    private var ox = 0f
    private var oy = 0f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        setWillNotDraw(false)
        isClickable = false
        isFocusable = false
    }

    fun setOffset(x: Float, y: Float) {
        if (abs(x - ox) < 0.3f && abs(y - oy) < 0.3f) return   // tidak ada perubahan berarti -> tidak menggambar ulang
        ox = x; oy = y
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val vertical = edge <= 1
        val n = if (vertical) cfg.count else (cfg.count * 0.6f).toInt().coerceAtLeast(4)

        fill.color = cfg.color
        fill.alpha = (cfg.alpha * 255f).toInt()
        haloPaint.color = cfg.halo
        haloPaint.alpha = (Color.alpha(cfg.halo) * cfg.alpha).toInt()

        val mid = (if (vertical) w else h) / 2f
        val across = if (vertical) ox.coerceIn(-acrossMax, acrossMax) else oy.coerceIn(-acrossMax, acrossMax)
        for (i in 0 until n) {
            val t = 0.08f + 0.84f * (i + 0.5f) / n
            val r = if (i % 2 == 0) cfg.radiusPx else cfg.radiusPx * 0.62f
            val cx: Float
            val cy: Float
            if (vertical) { cx = mid + across; cy = h * t + oy } else { cx = w * t + ox; cy = mid + across }
            canvas.drawCircle(cx, cy, r + cfg.haloPx, haloPaint)
            canvas.drawCircle(cx, cy, r, fill)
        }
    }
}
