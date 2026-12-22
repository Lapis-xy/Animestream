package com.animestream.tv.ui

import android.content.ActivityNotFoundException
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.animestream.tv.data.AuthRepository
import com.animestream.tv.data.SyncManager
import com.animestream.tv.databinding.ActivityMainBinding
import com.animestream.tv.util.AvatarStore
import com.animestream.tv.util.tvFocus
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Single activity hosting the four tabs with a floating AnimeTV-style top bar:
 * brand + search/home/list on the left, synced account pill (avatar + nickname),
 * settings gear and live clock on the right.
 */
class MainActivity : ComponentActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var screens: List<Screen>
    private var currentTab = -1
    private var onAvatarChanged: (() -> Unit)? = null

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val ok = AvatarStore.saveFromUri(this@MainActivity, uri)
            if (ok) {
                SyncManager.markDirty()
                SyncManager.requestSync()
                refreshAccountChip()
                onAvatarChanged?.invoke()
                Toast.makeText(this@MainActivity, "Immagine profilo aggiornata", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@MainActivity, "Impossibile caricare l'immagine scelta", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val clockTick = object : Runnable {
        override fun run() {
            updateClock()
            handler.postDelayed(this, 30_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        screens = listOf(HomeScreen(this), SearchScreen(this), ListScreen(this), SettingsScreen(this))
        val topPadPx = (64 * resources.displayMetrics.density).toInt()
        for ((i, screen) in screens.withIndex()) {
            // Home bleeds behind the floating top bar; other tabs sit cleanly below it.
            val topPad = if (i == TAB_HOME) 0 else topPadPx
            screen.view.setPadding(
                screen.view.paddingLeft,
                screen.view.paddingTop + topPad,
                screen.view.paddingRight,
                screen.view.paddingBottom,
            )
            binding.screenContainer.addView(
                screen.view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            screen.view.visibility = View.GONE
        }

        val navViews = navViews()
        navViews.forEach { it.tvFocus(1.06f, false) }
        navViews.forEachIndexed { index, nav -> nav.setOnClickListener { showTab(index) } }

        binding.btnAccountChip.tvFocus(1.05f, false)
        binding.btnAccountChip.setOnClickListener { showTab(TAB_SETTINGS) }

        onBackPressedDispatcher.addCallback(this) {
            if (currentTab != TAB_HOME) showTab(TAB_HOME) else finish()
        }

        refreshAccountChip()
        updateClock()

        val initial = savedInstanceState?.getInt(STATE_TAB, TAB_HOME) ?: TAB_HOME
        showTab(initial.coerceIn(0, screens.size - 1))
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(clockTick)
        handler.post(clockTick)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(clockTick)
    }

    override fun onResume() {
        super.onResume()
        SyncManager.requestSync()
        refreshAccountChip()
        updateClock()
        if (currentTab >= 0) screens.getOrNull(currentTab)?.onResumed()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, currentTab.coerceAtLeast(0))
    }

    fun launchAvatarPicker(onUpdated: () -> Unit) {
        onAvatarChanged = onUpdated
        try {
            pickImageLauncher.launch("image/*")
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(
                this,
                "Nessuna galleria disponibile su questo dispositivo: usa l'opzione URL immagine",
                Toast.LENGTH_LONG,
            ).show()
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Impossibile aprire la galleria: usa l'opzione URL immagine",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    fun refreshAccountChip() {
        if (!::binding.isInitialized) return
        val session = AuthRepository.session()
        val avatar = AvatarStore.loadCircularBitmap(this)
        if (avatar != null) {
            binding.imgAccountAvatar.setImageBitmap(avatar)
            binding.imgAccountAvatar.visibility = View.VISIBLE
            binding.tvAvatarInitial.visibility = View.GONE
        } else {
            binding.imgAccountAvatar.setImageDrawable(null)
            binding.imgAccountAvatar.visibility = View.GONE
            binding.tvAvatarInitial.visibility = View.VISIBLE
        }
        if (session != null) {
            val label = session.label
            val initial = label.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "U"
            binding.tvAvatarInitial.text = initial
            binding.tvAccountName.text = label
        } else {
            binding.tvAvatarInitial.text = "+"
            binding.tvAccountName.text = "Accedi"
        }
    }

    private fun updateClock() {
        if (!::binding.isInitialized) return
        binding.tvClock.text = clockFormat.format(Date())
    }

    private fun navViews(): List<View> = listOf(
        binding.btnNavHome,
        binding.btnNavSearch,
        binding.btnNavList,
        binding.btnNavSettings,
    )

    private fun showTab(index: Int) {
        if (currentTab != index) screens.getOrNull(currentTab)?.onHidden()
        currentTab = index
        screens.forEachIndexed { i, screen ->
            screen.view.visibility = if (i == index) View.VISIBLE else View.GONE
        }
        navViews().forEachIndexed { i, nav -> nav.isSelected = i == index }
        binding.btnAccountChip.isSelected = index == TAB_SETTINGS
        val target = screens[index]
        target.onShown()
        binding.screenContainer.post { target.focusInitial() }
    }

    private companion object {
        const val TAB_HOME = 0
        const val TAB_SETTINGS = 3
        const val STATE_TAB = "tab"
    }
}
