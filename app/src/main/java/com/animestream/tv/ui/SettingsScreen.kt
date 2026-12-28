package com.animestream.tv.ui

import android.app.AlertDialog
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.animestream.tv.BuildConfig
import com.animestream.tv.R
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.AuthRepository
import com.animestream.tv.data.CloudSyncBackend
import com.animestream.tv.data.DeviceCodeChallenge
import com.animestream.tv.data.DeviceTokenResult
import com.animestream.tv.data.GoogleDriveSyncBackend
import com.animestream.tv.data.SkipMode
import com.animestream.tv.data.SyncManager
import com.animestream.tv.data.SyncOutcome
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ScreenSettingsBinding
import com.animestream.tv.util.AvatarStore
import com.animestream.tv.util.tvFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Modern card-based Settings: Google Drive profile card with avatar & nickname, quality, info. */
class SettingsScreen(private val activity: MainActivity) : Screen {

    private val b = ScreenSettingsBinding.inflate(LayoutInflater.from(activity))
    override val view: View get() = b.root

    private val qualityChips: List<Pair<TextView, String>> = listOf(
        b.chipAuto to "auto",
        b.chip1080 to "1080",
        b.chip720 to "720",
        b.chip480 to "480",
    )

    private val skipModeChips: List<Pair<TextView, String>> = listOf(
        b.chipSkipOff to SkipMode.OFF,
        b.chipSkipButton to SkipMode.BUTTON,
        b.chipSkipAuto to SkipMode.AUTO,
    )

    init {
        for ((chip, value) in qualityChips) {
            chip.tvFocus(1.05f, false)
            chip.setOnClickListener { selectQuality(value) }
        }
        for ((chip, mode) in skipModeChips) {
            chip.tvFocus(1.05f, false)
            chip.setOnClickListener { selectSkipMode(mode) }
        }
        b.chipVolumeBoost.tvFocus(1.05f, false)
        b.chipVolumeBoost.setOnClickListener {
            WatchStore.setVolumeBoostEnabled(!WatchStore.volumeBoostEnabled())
            refreshVolumeBoost()
        }
        b.chipNextManual.tvFocus(1.05f, false)
        b.chipNextManual.setOnClickListener { selectAutoPlayNext(false) }
        b.chipNextAuto.tvFocus(1.05f, false)
        b.chipNextAuto.setOnClickListener { selectAutoPlayNext(true) }
        b.chipNextAtEndingStart.tvFocus(1.05f, false)
        b.chipNextAtEndingStart.setOnClickListener {
            selectAutoNextTiming(WatchStore.AUTO_NEXT_ENDING_START)
        }
        b.chipNextAtEndingEnd.tvFocus(1.05f, false)
        b.chipNextAtEndingEnd.setOnClickListener {
            selectAutoNextTiming(WatchStore.AUTO_NEXT_ENDING_END)
        }
        b.chipSkipEd.tvFocus(1.05f, false)
        b.chipSkipRecap.tvFocus(1.05f, false)
        b.chipSkipEd.setOnClickListener {
            WatchStore.setSkipIncludeEd(!WatchStore.skipIncludeEd())
            refreshSkipChips()
        }
        b.chipSkipRecap.setOnClickListener {
            WatchStore.setSkipIncludeRecap(!WatchStore.skipIncludeRecap())
            refreshSkipChips()
        }

        // Fire TV: the avatar frame is only a preview; the "Immagine profilo" button is the
        // single D-pad stop that opens the avatar picker (no duplicate control).
        b.btnEditAvatar.tvFocus(1.04f, false)
        b.btnEditAvatar.setOnClickListener { openAvatarDialog() }

        b.btnPrimaryAccount.tvFocus(1.04f, false)
        b.btnEditNickname.tvFocus(1.04f, false)
        b.btnSyncNow.tvFocus(1.04f, false)
        b.btnTokenAction.tvFocus(1.04f, false)
        b.btnLogout.tvFocus(1.04f, false)
        b.btnClear.tvFocus(1.03f, false)

        b.btnPrimaryAccount.setOnClickListener {
            if (AuthRepository.session() != null) promptNickname() else startDeviceLogin()
        }
        b.btnEditNickname.setOnClickListener { promptNickname() }
        b.btnSyncNow.setOnClickListener { syncNow() }
        b.btnTokenAction.setOnClickListener {
            if (AuthRepository.session() != null) showExportToken() else promptImportToken()
        }
        b.btnLogout.setOnClickListener {
            (SyncManager.backend() as? GoogleDriveSyncBackend)?.clearCache()
            AuthRepository.logout()
            refreshAccount()
            activity.refreshAccountChip()
            Toast.makeText(activity, "Account scollegato: l'app resta in modalità offline", Toast.LENGTH_SHORT).show()
        }
        b.btnClear.setOnClickListener {
            val synced = AuthRepository.session() != null
            WatchStore.clearAll()
            val message = if (synced) {
                "Dati locali cancellati (la tua lista salvata resta intatta)"
            } else {
                "Cronologia e «Continua a guardare» cancellati"
            }
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
        }

        b.tvInfo.text = buildString {
            append("AnimeStream · Versione ${BuildConfig.VERSION_NAME}  ·  Sorgente: AnimeUnity (${AnimeUnityApi.baseUrl})\n")
            append("Streaming puro senza download: buffer adattivo ExoPlayer in RAM (24 MB / 64 MB) liberato all'uscita.\n")
            append("Liste «Da vedere», «In visione», «Completati», cronologia e nickname si sincronizzano sul tuo Google Drive.")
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

    private fun selectSkipMode(mode: String) {
        WatchStore.setSkipMode(mode)
        refreshSkipChips()
    }

    private fun refreshSkipChips() {
        val current = WatchStore.skipMode()
        for ((chip, mode) in skipModeChips) chip.isSelected = mode == current
        b.rowSkipExtras.visibility = if (current == SkipMode.OFF) View.GONE else View.VISIBLE
        val includeEd = WatchStore.skipIncludeEd()
        val includeRecap = WatchStore.skipIncludeRecap()
        b.chipSkipEd.isSelected = includeEd
        b.chipSkipEd.text = if (includeEd) "Ending (ED): On" else "Ending (ED): Off"
        b.chipSkipRecap.isSelected = includeRecap
        b.chipSkipRecap.text = if (includeRecap) "Recap: On" else "Recap: Off"
    }

    private fun selectAutoPlayNext(enabled: Boolean) {
        WatchStore.setAutoPlayNext(enabled)
        refreshNextEpisodeChips()
    }

    private fun selectAutoNextTiming(timing: String) {
        WatchStore.setAutoNextTiming(timing)
        refreshNextEpisodeChips()
    }

    private fun refreshNextEpisodeChips() {
        val automatic = WatchStore.autoPlayNext()
        b.chipNextManual.isSelected = !automatic
        b.chipNextAuto.isSelected = automatic
        val timing = WatchStore.autoNextTiming()
        b.chipNextAtEndingStart.isSelected = timing == WatchStore.AUTO_NEXT_ENDING_START
        b.chipNextAtEndingEnd.isSelected = timing != WatchStore.AUTO_NEXT_ENDING_START
    }

    private fun refreshVolumeBoost() {
        val enabled = WatchStore.volumeBoostEnabled()
        b.chipVolumeBoost.isSelected = enabled
        b.chipVolumeBoost.text = if (enabled) "Boost 150%: On" else "Boost 150%: Off"
    }

    private fun refreshWatchState() {
        refreshChips()
        refreshVolumeBoost()
        refreshNextEpisodeChips()
        refreshSkipChips()
    }

    private fun refreshAvatarPreview() {
        val avatar = AvatarStore.loadCircularBitmap(activity)
        if (avatar != null) {
            b.imgProfileAvatar.setImageBitmap(avatar)
            b.imgProfileAvatar.visibility = View.VISIBLE
            b.tvProfileAvatar.visibility = View.GONE
        } else {
            b.imgProfileAvatar.setImageDrawable(null)
            b.imgProfileAvatar.visibility = View.GONE
            b.tvProfileAvatar.visibility = View.VISIBLE
        }
    }

    private fun openAvatarDialog() {
        val hasCustom = AvatarStore.hasCustomAvatar(activity)
        val options = ArrayList<String>().apply {
            add("Scegli dalla galleria / file")
            add("Inserisci URL immagine")
            if (hasCustom) add("Rimuovi immagine")
        }
        AlertDialog.Builder(activity)
            .setTitle("Immagine profilo")
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> activity.launchAvatarPicker {
                        refreshAvatarPreview()
                        activity.refreshAccountChip()
                    }
                    1 -> promptAvatarUrl()
                    2 -> {
                        if (AvatarStore.clear(activity)) SyncManager.markAvatarChanged()
                        refreshAvatarPreview()
                        activity.refreshAccountChip()
                        Toast.makeText(activity, "Immagine profilo rimossa", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun promptAvatarUrl() {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val input = EditText(activity).apply {
            hint = "https://esempio.com/avatar.jpg"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(ContextCompat.getColor(activity, R.color.text))
            setHintTextColor(ContextCompat.getColor(activity, R.color.muted))
        }
        val container = FrameLayout(activity).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(activity)
            .setTitle("URL immagine profilo")
            .setView(container)
            .setPositiveButton("Salva") { _, _ ->
                val url = input.text?.toString().orEmpty().trim()
                if (url.isBlank()) return@setPositiveButton
                Toast.makeText(activity, "Scaricamento immagine…", Toast.LENGTH_SHORT).show()
                activity.lifecycleScope.launch {
                    val ok = AvatarStore.saveFromUrl(activity, url)
                    if (ok) {
                        SyncManager.markAvatarChanged()
                        refreshAvatarPreview()
                        activity.refreshAccountChip()
                        Toast.makeText(activity, "Immagine profilo aggiornata", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(activity, "Impossibile scaricare l'immagine (verifica l'URL)", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    // ------------------------------------------------------------------ // ACCOUNT & SYNC

    private fun refreshAccount() {
        val session = AuthRepository.session()
        val configured = SyncManager.isConfigured
        val drive = SyncManager.backend() is GoogleDriveSyncBackend
        refreshAvatarPreview()

        if (session != null) {
            val label = session.label
            val initial = label.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "U"
            val googleInfo = session.displayName.takeIf { it.isNotBlank() && it != label }
            b.tvProfileAvatar.text = initial
            b.tvProfileName.text = label
            b.tvDrivePill.setBackgroundResource(R.drawable.bg_status_pill_on)
            b.tvDrivePill.setTextColor(ContextCompat.getColor(activity, R.color.sync_on_text))
            b.tvDrivePill.text = if (SyncManager.isDirty()) "Sync in attesa" else if (drive) "Google Drive attivo" else "Connesso"

            b.tvAccountStatus.text = buildString {
                if (googleInfo != null) append("Account Google: $googleInfo\n")
                val last = SyncManager.lastSyncAt()
                if (last > 0L) {
                    val formatted = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(last))
                    append("Ultima sincronizzazione: $formatted")
                } else {
                    append("Pronto per la prima sincronizzazione automatica.")
                }
            }

            b.btnPrimaryAccount.visibility = View.GONE
            b.btnEditNickname.visibility = View.VISIBLE
            b.btnSyncNow.visibility = View.VISIBLE
            b.btnTokenAction.text = "Esporta token"
            b.btnLogout.visibility = View.VISIBLE
        } else {
            b.tvProfileAvatar.text = "+"
            b.tvProfileName.text = "Modalità offline"
            b.tvDrivePill.setBackgroundResource(R.drawable.bg_status_pill_off)
            b.tvDrivePill.setTextColor(ContextCompat.getColor(activity, R.color.sync_off_text))
            b.tvDrivePill.text = "Offline"

            b.tvAccountStatus.text = if (configured) {
                if (drive) {
                    "Collega il tuo Google Drive per avere un profilo con nickname e sincronizzare progressi e liste su tutti i dispositivi."
                } else {
                    "Accedi con codice dispositivo o importa un token esportato da un altro dispositivo."
                }
            } else {
                "Sincronizzazione cloud non configurata in questa build."
            }

            b.btnPrimaryAccount.visibility = View.VISIBLE
            b.btnPrimaryAccount.text = if (drive) "Collega Google Drive" else "Accedi con codice"
            b.btnEditNickname.visibility = View.GONE
            b.btnSyncNow.visibility = View.GONE
            b.btnTokenAction.text = "Importa token"
            b.btnLogout.visibility = View.GONE
        }
    }

    private fun syncNow() {
        activity.lifecycleScope.launch {
            val drive = SyncManager.backend() is GoogleDriveSyncBackend
            val outcome = SyncManager.syncNow()
            val message = when (outcome) {
                is SyncOutcome.Synced -> if (outcome.uploaded) {
                    if (drive) "Sincronizzato con Google Drive" else "Sincronizzato con il tuo account"
                } else {
                    "Già aggiornato"
                }
                is SyncOutcome.Failed -> "Sincronizzazione non riuscita: ${outcome.message}"
                SyncOutcome.NotLoggedIn -> "Accedi prima per sincronizzare"
                SyncOutcome.NotConfigured -> "Sincronizzazione cloud non configurata in questa build"
            }
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
            refreshAccount()
            activity.refreshAccountChip()
        }
    }

    private fun startDeviceLogin() {
        val backend = SyncManager.backend()
        if (backend == null) {
            Toast.makeText(activity, "Sincronizzazione cloud non configurata in questa build.", Toast.LENGTH_LONG).show()
            return
        }
        activity.lifecycleScope.launch {
            val challenge = try {
                AuthRepository.beginDeviceLogin(backend)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(
                    activity,
                    "Impossibile avviare il login: ${e.message ?: "errore di rete"}",
                    Toast.LENGTH_LONG,
                ).show()
                return@launch
            }
            showDeviceCodeDialog(backend, challenge)
        }
    }

    private fun showDeviceCodeDialog(backend: CloudSyncBackend, challenge: DeviceCodeChallenge) {
        val drive = backend is GoogleDriveSyncBackend
        val message = buildString {
            append("Codice: ${challenge.userCode}\n\n")
            if (challenge.verificationUrl.isNotBlank()) {
                append("Apri sul telefono o PC: ${challenge.verificationUrl}\n")
            }
            append(if (drive) "Inserisci il codice e autorizza l'accesso a Google Drive.\n\n" else "Inserisci il codice e conferma l'accesso.\n\n")
            append("In attesa di conferma…")
        }
        var active = true
        val dialog = AlertDialog.Builder(activity)
            .setTitle(if (drive) "Collega Google Drive" else "Accedi con il codice")
            .setMessage(message)
            .setPositiveButton("Annulla", null)
            .create()
        dialog.setOnDismissListener { active = false }
        dialog.show()
        activity.lifecycleScope.launch {
            var intervalMs = challenge.intervalSec.coerceIn(2, 15) * 1000L
            val deadline = System.currentTimeMillis() +
                challenge.expiresInSec.coerceIn(30, 1800) * 1000L
            while (active && System.currentTimeMillis() < deadline) {
                delay(intervalMs)
                if (!active) break
                val result = try {
                    AuthRepository.pollDeviceLogin(backend, challenge)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                when (result) {
                    is DeviceTokenResult.Authorized -> {
                        active = false
                        dialog.dismiss()
                        Toast.makeText(
                            activity,
                            if (drive) "Google Drive collegato" else "Account collegato",
                            Toast.LENGTH_SHORT,
                        ).show()
                        SyncManager.requestSync()
                        refreshAccount()
                        activity.refreshAccountChip()
                        return@launch
                    }
                    is DeviceTokenResult.Failed -> {
                        active = false
                        dialog.dismiss()
                        Toast.makeText(activity, "Login non riuscito: ${result.message}", Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    is DeviceTokenResult.Pending -> if (result.slowDown) intervalMs += 5000L
                    null -> Unit
                }
            }
            if (active) {
                active = false
                dialog.dismiss()
                Toast.makeText(activity, "Codice scaduto, riprova", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun promptImportToken() {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val input = EditText(activity).apply {
            hint = "Incolla qui il token"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(ContextCompat.getColor(activity, R.color.text))
            setHintTextColor(ContextCompat.getColor(activity, R.color.muted))
        }
        val container = FrameLayout(activity).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(activity)
            .setTitle("Importa token")
            .setView(container)
            .setPositiveButton("Importa") { _, _ ->
                if (AuthRepository.importToken(input.text?.toString().orEmpty())) {
                    Toast.makeText(activity, "Account importato", Toast.LENGTH_SHORT).show()
                    SyncManager.requestSync()
                    refreshAccount()
                    activity.refreshAccountChip()
                } else {
                    Toast.makeText(activity, "Token non valido", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun promptNickname() {
        val current = AuthRepository.session() ?: return
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val input = EditText(activity).apply {
            hint = "Il tuo nickname (es. Marco)"
            setText(current.nickname.ifBlank { current.displayName })
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setTextColor(ContextCompat.getColor(activity, R.color.text))
            setHintTextColor(ContextCompat.getColor(activity, R.color.muted))
        }
        val container = FrameLayout(activity).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(activity)
            .setTitle("Nickname profilo")
            .setView(container)
            .setPositiveButton("Salva") { _, _ ->
                val value = input.text?.toString().orEmpty().trim()
                if (AuthRepository.updateNickname(value)) {
                    SyncManager.markDirty()
                    SyncManager.requestSync()
                    refreshAccount()
                    activity.refreshAccountChip()
                    Toast.makeText(activity, "Nickname aggiornato", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun showExportToken() {
        val token = AuthRepository.exportToken()
        if (token.isNullOrBlank()) {
            Toast.makeText(activity, "Nessun account da esportare", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(activity)
            .setTitle("Token account")
            .setMessage(token)
            .setPositiveButton("Chiudi", null)
            .show()
    }

    override fun onShown() {
        refreshWatchState()
        refreshAccount()
    }

    override fun onHidden() = Unit

    override fun focusInitial() {
        if (AuthRepository.session() != null) b.btnEditNickname.requestFocus()
        else b.btnPrimaryAccount.requestFocus()
    }
}
