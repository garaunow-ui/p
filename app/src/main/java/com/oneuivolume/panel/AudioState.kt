package com.oneuivolume.panel

import android.app.NotificationManager
import android.media.AudioManager

/**
 * Cache level volume & status DND. Diperbarui lewat broadcast / penulisan sendiri,
 * sehingga panel bisa tampil tanpa memanggil sistem audio di thread UI (tidak patah di frame pertama).
 * Index = id stream Android (0..5).
 */
object AudioState {
    val levels = IntArray(6) { -1 }
    val max = IntArray(6) { -1 }
    @Volatile var dnd = false

    fun init(audio: AudioManager, nm: NotificationManager) {
        for (s in 0..5) {
            try { max[s] = audio.getStreamMaxVolume(s); levels[s] = audio.getStreamVolume(s) } catch (e: Exception) { }
        }
        dnd = readDnd(nm)
    }

    fun readDnd(nm: NotificationManager): Boolean {
        val f = try { nm.currentInterruptionFilter } catch (e: Exception) { NotificationManager.INTERRUPTION_FILTER_ALL }
        return f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }
}
