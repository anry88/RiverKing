package com.riverking.mobile.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import androidx.compose.runtime.staticCompositionLocalOf
import com.riverking.mobile.R
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

internal val LocalFishingSounds = staticCompositionLocalOf<FishingSounds?> { null }

/** One activity owns the pool. Events are transient: never queue them while loading or paused. */
class FishingSounds {
    @Volatile private var pool: SoundPool? = null
    private val samples = ConcurrentHashMap<Int, Int>()
    private val loaded = ConcurrentHashMap.newKeySet<Int>()
    private var foreground = false
    private var flight: FishingCastSpot? = null
    private var stream = 0
    private var lastReel = 0L

    fun prepare(context: Context, scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            val audio = runCatching {
                SoundPool.Builder().setMaxStreams(2).setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                ).build()
            }.getOrNull() ?: return@launch
            try {
                audio.setOnLoadCompleteListener { _, id, status -> if (status == 0) loaded.add(id) }
                pool = audio
                for (res in listOf(R.raw.rk_bite, R.raw.rk_cast, R.raw.rk_land, R.raw.rk_hook,
                    R.raw.rk_reel, R.raw.rk_escape, R.raw.rk_caught)) {
                    runCatching { samples[res] = audio.load(context, res, 1) }
                }
                awaitCancellation()
            } finally {
                pool = null
                audio.release()
            }
        }
    }

    fun foreground(active: Boolean) {
        foreground = active
        if (!active) silence()
    }

    fun silence() {
        flight = null
        if (stream != 0) pool?.stop(stream)
        stream = 0
    }

    fun cast(spot: FishingCastSpot) {
        flight = if (foreground && RiverSettings.sounds) spot else null
        play(R.raw.rk_cast)
    }

    fun land(spot: FishingCastSpot?) {
        if (spot == null || spot !== flight) return
        flight = null
        play(R.raw.rk_land)
    }

    fun bite() {
        flight = null
        play(R.raw.rk_bite)
    }

    fun hook() = play(R.raw.rk_hook)

    fun reel() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastReel < 370L) return
        lastReel = now
        play(R.raw.rk_reel)
    }

    fun result(caught: Boolean, outcome: String?) {
        if (outcome == "NO_BITE" || outcome == "CANCELLED") return
        play(if (caught) R.raw.rk_caught else R.raw.rk_escape)
    }

    private fun play(res: Int) {
        if (!foreground || !RiverSettings.sounds) return
        val audio = pool ?: return
        val sample = samples[res] ?: return
        if (sample !in loaded) return
        if (stream != 0) audio.stop(stream)
        stream = audio.play(sample, 1f, 1f, 1, 0, 1f)
    }
}
