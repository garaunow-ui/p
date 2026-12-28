package com.oneuivolume.panel

/** Bentuk / perilaku panel untuk tiap "bahasa desain". Warna diatur terpisah lewat tema. */
class PanelStyle(
    val barW: Float,            // dp
    val barH: Float,            // dp
    val barCorner: Float,       // pecahan dari lebar bar (0.5 = pil penuh)
    val gap: Float,             // jarak antar bar (dp)
    val pad: Float,             // padding kartu (dp)
    val cardRadius: Float,      // dp
    val cardVisible: Boolean,   // false = tanpa kartu, tiap bar berdiri sendiri (gaya iOS)
    val iconTop: Boolean,       // ikon di atas bar (true) atau di bawah (false)
    val percent: Boolean,       // tampilkan persen secara bawaan
    val chevron: Boolean,       // tombol perluas berbentuk panah (true) atau titik tiga (false)
    val glassBars: Boolean,     // bar selalu bergaya kaca
    val moon: Boolean,          // ikon DND berbentuk bulan
    val appearStiffness: Float, val appearDamping: Float,
    val expandStiffness: Float, val expandDamping: Float
)

object Styles {
    val names = listOf("One UI 9", "ColorOS 17", "iOS 27", "HyperOS 4")

    private val oneUi = PanelStyle(
        barW = 36f, barH = 150f, barCorner = 0.5f, gap = 6f, pad = 10f, cardRadius = 26f,
        cardVisible = true, iconTop = false, percent = false, chevron = false, glassBars = false, moon = false,
        appearStiffness = 380f, appearDamping = 0.86f, expandStiffness = 340f, expandDamping = 0.80f
    )
    private val colorOs = PanelStyle(
        barW = 44f, barH = 142f, barCorner = 0.38f, gap = 8f, pad = 10f, cardRadius = 24f,
        cardVisible = true, iconTop = true, percent = false, chevron = true, glassBars = false, moon = false,
        appearStiffness = 430f, appearDamping = 0.90f, expandStiffness = 390f, expandDamping = 0.84f
    )
    private val ios = PanelStyle(
        barW = 30f, barH = 136f, barCorner = 0.5f, gap = 10f, pad = 6f, cardRadius = 22f,
        cardVisible = false, iconTop = false, percent = false, chevron = false, glassBars = true, moon = true,
        appearStiffness = 320f, appearDamping = 0.74f, expandStiffness = 300f, expandDamping = 0.72f
    )
    private val hyperOs = PanelStyle(
        barW = 40f, barH = 150f, barCorner = 0.34f, gap = 7f, pad = 10f, cardRadius = 24f,
        cardVisible = true, iconTop = false, percent = false, chevron = false, glassBars = false, moon = false,
        appearStiffness = 410f, appearDamping = 0.88f, expandStiffness = 370f, expandDamping = 0.82f
    )

    fun get(i: Int): PanelStyle = when (i) { 1 -> colorOs; 2 -> ios; 3 -> hyperOs; else -> oneUi }
}
