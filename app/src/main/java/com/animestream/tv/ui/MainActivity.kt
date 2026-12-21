package com.animestream.tv.ui

import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import com.animestream.tv.databinding.ActivityMainBinding
import com.animestream.tv.util.tvFocus

/**
 * Single activity hosting the four tabs. Back from any other tab returns to Home; Back
 * on Home leaves the app. The top bar is the only chrome: each screen owns its content.
 */
class MainActivity : ComponentActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var screens: List<Screen>
    private var currentTab = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        screens = listOf(HomeScreen(this), SearchScreen(this), ListScreen(this), SettingsScreen(this))
        for (screen in screens) {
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
        navViews.forEach { it.tvFocus(1.05f, false) }
        navViews.forEachIndexed { index, nav -> nav.setOnClickListener { showTab(index) } }

        onBackPressedDispatcher.addCallback(this) {
            if (currentTab != TAB_HOME) showTab(TAB_HOME) else finish()
        }

        val initial = savedInstanceState?.getInt(STATE_TAB, TAB_HOME) ?: TAB_HOME
        showTab(initial.coerceIn(0, screens.size - 1))
    }

    override fun onResume() {
        super.onResume()
        // Coming back from Detail/Player (or any other activity) must refresh the visible
        // tab: e.g. Home has to show the "Continua a guardare" row just saved by the player.
        if (currentTab >= 0) screens.getOrNull(currentTab)?.onResumed()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, currentTab.coerceAtLeast(0))
    }

    private fun navViews() = listOf(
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
        val target = screens[index]
        target.onShown()
        binding.screenContainer.post { target.focusInitial() }
    }

    private companion object {
        const val TAB_HOME = 0
        const val STATE_TAB = "tab"
    }
}
