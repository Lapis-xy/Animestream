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
import com.animestream.tv.data.SyncManager
import com.animestream.tv.data.SyncOutcome
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ScreenSettingsBinding
import com.animestream.tv.util.tvFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Default quality, local data, optional account sync, and a plain statement of what the app does. */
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
            val synced = AuthRepository.session() != null
            WatchStore.clearAll()
            val message = if (synced) {
                "Dati locali cancellati (la copia nell'account resta invariata)"
            } else {
                "Cronologia e «Continua a guardare» cancellati"
            }
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
        }
        b.btnAccount.tvFocus(1.03f, false)
        b.btnSyncNow.tvFocus(1.03f, false)
        b.btnAccount.setOnClickListener { onAccountClick() }
        b.btnSyncNow.setOnClickListener { syncNow() }
        b.tvInfo.text = buildString {
            append("Sorgente: AnimeUnity (${AnimeUnityApi.baseUrl})\n")
            append("I video sono in streaming: nessun download, nessun file salvato. ")
            append("ExoPlayer tiene in memoria un buffer adattivo (24 MB sotto 2 GB di RAM, 64 MB oltre) e lo butta all'uscita.\n")
            append("Cache locale: metadati e blocchi di episodi già scaricati, per aprire le serie lunghe senza attese.\n")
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

    // ------------------------------------------------------------------ // ACCOUNT & SYNC

    private fun refreshAccount() {
        val session = AuthRepository.session()
        val configured = SyncManager.isConfigured
        b.tvAccountStatus.text = buildString {
            if (session != null) {
                val name = session.displayName.ifBlank { session.accountId }
                append("Connesso come $name. ")
                val last = SyncManager.lastSyncAt()
                if (last > 0L) {
                    val formatted = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(last))
                    append("Ultima sincronizzazione: $formatted. ")
                }
                if (SyncManager.isDirty()) append("Modifiche locali in attesa di sincronizzazione. ")
                if (!configured) append("Server di sincronizzazione non configurato in questa build.")
            } else {
                append("Modalità offline: cronologia, «Continua a guardare» e cache episodi restano solo su questo dispositivo. ")
                if (configured) {
                    append("Puoi accedere con codice dispositivo (telefono/PC) o importare un token esportato da un altro dispositivo.")
                } else {
                    append("Sincronizzazione cloud non configurata in questa build.")
                }
            }
        }
    }

    private fun syncNow() {
        activity.lifecycleScope.launch {
            val outcome = SyncManager.syncNow()
            val message = when (outcome) {
                is SyncOutcome.Synced -> if (outcome.uploaded) "Sincronizzato con il tuo account" else "Già aggiornato"
                is SyncOutcome.Failed -> "Sincronizzazione non riuscita: ${outcome.message}"
                SyncOutcome.NotLoggedIn -> "Accedi prima per sincronizzare"
                SyncOutcome.NotConfigured -> "Server di sincronizzazione non configurato"
            }
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
            refreshAccount()
        }
    }

    private fun onAccountClick() {
        if (AuthRepository.session() != null) {
            val options = arrayOf("Sincronizza ora", "Esporta token", "Disconnetti")
            AlertDialog.Builder(activity)
                .setTitle("Account")
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> syncNow()
                        1 -> showExportToken()
                        2 -> {
                            AuthRepository.logout()
                            refreshAccount()
                            Toast.makeText(activity, "Account scollegato: l'app resta in modalità offline", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton("Annulla", null)
                .show()
        } else {
            val options = arrayOf("Accedi con codice", "Importa token")
            AlertDialog.Builder(activity)
                .setTitle("Account")
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> startDeviceLogin()
                        1 -> promptImportToken()
                    }
                }
                .setNegativeButton("Annulla", null)
                .show()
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
        val message = buildString {
            append("Codice: ${challenge.userCode}\n\n")
            if (challenge.verificationUrl.isNotBlank()) {
                append("Apri sul telefono o PC: ${challenge.verificationUrl}\n\n")
            }
            append("In attesa di conferma…")
        }
        var active = true
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Accedi con il codice")
            .setMessage(message)
            .setPositiveButton("Annulla", null)
            .create()
        dialog.setOnDismissListener { active = false }
        dialog.show()
        activity.lifecycleScope.launch {
            val intervalMs = challenge.intervalSec.coerceIn(2, 15) * 1000L
            val deadline = System.currentTimeMillis() +
                challenge.expiresInSec.coerceIn(30, 900) * 1000L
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
                        Toast.makeText(activity, "Account collegato", Toast.LENGTH_SHORT).show()
                        SyncManager.requestSync()
                        refreshAccount()
                        return@launch
                    }
                    is DeviceTokenResult.Failed -> {
                        active = false
                        dialog.dismiss()
                        Toast.makeText(activity, "Login non riuscito: ${result.message}", Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    DeviceTokenResult.Pending, null -> Unit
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
                } else {
                    Toast.makeText(activity, "Token non valido", Toast.LENGTH_LONG).show()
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
        refreshChips()
        refreshAccount()
    }

    override fun onHidden() = Unit

    override fun focusInitial() {
        val current = WatchStore.defaultQuality()
        (qualityChips.firstOrNull { it.second == current }?.first ?: b.chipAuto).requestFocus()
    }
}
