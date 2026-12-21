package com.animestream.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.widget.Toast
import com.animestream.tv.BuildConfig
import com.animestream.tv.R
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ScreenSettingsBinding
import com.animestream.tv.util.tvFocus

/** Default quality, clear local history, and a plain statement of what the app does. */
class SettingsScreen(private val activity: MainActivity) : Screen {

    private val b = ScreenSettingsBinding.inflate(LayoutInflater.from(activity))
    override val view: View get() = b.root

    private val qualityChips: List<Pair<TextView, String>> = listOf(
        b.chipAuto to "auto",
        b.chip1080 to "1080",
        b.chip720 to "720",
        b.chip480 to "480",
    )

    init {
        for ((chip, value) in qualityChips) {
            chip.tvFocus(1.05f, false)
            chip.setOnClickListener { selectQuality(value) }
        }
        b.btnClear.tvFocus(1.03f, false)
        b.btnClear.setOnClickListener {
            WatchStore.clearAll()
            Toast.makeText(activity, "Cronologia e «Continua a guardare» cancellati", Toast.LENGTH_SHORT).show()
        }
        b.tvInfo.text = buildString {
            append("Sorgente: AnimeUnity (${AnimeUnityApi.baseUrl})\n")
            append("I video sono in streaming: nessun download, nessun file salvato. ")
            append("ExoPlayer tiene in memoria solo un piccolo buffer (circa 24 MB) e lo butta all'uscita.\n")
            append("Trailer: AniList (YouTube).\n")
            append("Versione ${BuildConfig.VERSION_NAME}")
        }
    }

    private fun selectQuality(value: String) {
        WatchStore.setDefaultQuality(value)
        refreshChips()
    }

    private fun refreshChips() {
        val current = WatchStore.defaultQuality()
        for ((chip, value) in qualityChips) chip.isSelected = value == current
    }

    override fun onShown() = refreshChips()

    override fun onHidden() = Unit

    override fun focusInitial() {
        val current = WatchStore.defaultQuality()
        (qualityChips.firstOrNull { it.second == current }?.first ?: b.chipAuto).requestFocus()
    }
}
