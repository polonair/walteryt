package top.polonair.walteryt

import android.accounts.AccountManager
import android.app.*
import android.content.*
import android.widget.*
import androidx.work.WorkManager
import com.google.android.gms.auth.api.identity.Identity
import java.time.LocalDate
import java.util.UUID

class AccountPanel(
    private val activity: Activity,
    private val column: LinearLayout,
    private val onConnected: () -> Unit = {}
) {
    private val prefs = activity.session
    private val client = Identity.getAuthorizationClient(activity)
    private val info = TextView(activity).also { column.addView(it) }
    private fun button(action: () -> Unit) = Button(activity).apply {
        isAllCaps = false
        setOnClickListener { action() }
        column.addView(this)
    }
    private val login = button {
        activity.startActivityForResult(AccountManager.newChooseAccountIntent(null, null,
            arrayOf("com.google"), null, null, null, null), 301)
    }
    private val logout = button {
        synchronized(prefs) {
            prefs.edit().remove("email").remove("pending").remove("playerAuth").remove("playerError").remove("playerPaused").remove("session").remove("channel").remove("title")
                .remove("expired").remove("status").apply()
        }
        WorkManager.getInstance(activity).cancelUniqueWork("subscriptions")
        WorkManager.getInstance(activity).cancelAllWorkByTag(REFILL_TAG)
        activity.stopService(Intent(activity, PlaybackService::class.java))
        render()
    }.apply { text = "Выйти из YouTube" }
    private val player = button {
        if (prefs.getBoolean("playerAuth", false)) {
            prefs.edit().remove("playerAuth").remove("playerError").remove("playerPaused").apply()
        } else {
            AlertDialog.Builder(activity).setTitle("Вход в плеер YouTube")
                .setMessage("WalterYT будет отправлять токен выбранного аккаунта на www.youtube.com при запросе аудиоформатов. Запросы могут быть связаны с вашим аккаунтом. Поддержка экспериментальная.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Включить") { _, _ ->
                    if (prefs.contains("session")) prefs.edit().putBoolean("playerAuth", true).apply()
                }.show()
        }
    }
    private fun format(value: Int) = if (value < 60) "$value мин" else "${value / 60} ч"
    private val interval = button {
        AlertDialog.Builder(activity).setTitle("Обновлять подписки")
            .setItems(intervals.map(::format).toTypedArray()) { _, i ->
                prefs.edit().putInt("minutes", intervals[i]).apply()
                activity.scheduleSync(false)
            }.show()
    }
    private val date = button {
        val day = LocalDate.parse(prefs.getString("since", LocalDate.now().minusDays(7).toString())!!)
        DatePickerDialog(activity, { _, y, m, d ->
            prefs.edit().putString("since", LocalDate.of(y, m + 1, d).toString()).apply()
        }, day.year, day.monthValue - 1, day.dayOfMonth).show()
    }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> render() }
    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
        render()
    }
    fun close() = prefs.unregisterOnSharedPreferenceChangeListener(listener)
    private fun render() {
        val active = prefs.contains("session")
        val expired = prefs.getBoolean("expired", false)
        info.text = listOfNotNull(prefs.getString("title", null), prefs.getString("status", null), prefs.getString("playerError", null)).joinToString("\n")
        login.text = if (expired) "Войти повторно" else "Войти в YouTube"
        login.visibility = if (!active || expired) 0 else 8
        player.visibility = if (active && !expired) 0 else 8
        player.text = if (prefs.getBoolean("playerAuth", false)) "Вход в плеер · включён" else "Вход в плеер · выключен"
        logout.visibility = if (active) 0 else 8
        interval.text = "Интервал · " + format(prefs.getInt("minutes", 60))
        date.text = "Публикации с " + prefs.getString("since", LocalDate.now().minusDays(7).toString())
    }

    private fun failed(e: Exception) {
        val code = (e as? com.google.android.gms.common.api.ApiException)?.statusCode
        info.text = "Вход не выполнен" + (code?.let { " · Google $it" } ?: "")
    }

    fun result(request: Int, code: Int, data: Intent?) {
        if (code != Activity.RESULT_OK || data == null) return
        try {
            if (request == 301) {
                val email = data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME) ?: return
                prefs.edit().putString("pending", email).apply()
                client.authorize(authorization(email)).addOnSuccessListener(activity) { result ->
                    try {
                        if (result.hasResolution()) activity.startIntentSenderForResult(
                            requireNotNull(result.pendingIntent).intentSender, 302, null, 0, 0, 0)
                        else if (!result.accessToken.isNullOrEmpty()) connected()
                    } catch (e: Exception) { failed(e) }
                }.addOnFailureListener(activity) { failed(it) }
            } else if (request == 302 && !client.getAuthorizationResultFromIntent(data).accessToken.isNullOrEmpty()) connected()
        } catch (e: Exception) { failed(e) }
    }

    private fun connected() {
        val email = prefs.getString("pending", null) ?: return
        WorkManager.getInstance(activity).cancelAllWorkByTag(REFILL_TAG)
        val edit = prefs.edit().remove("playerError").remove("playerPaused").remove("pending").putString("email", email)
            .putString("session", UUID.randomUUID().toString()).putBoolean("expired", false)
            .putString("status", "Ожидаем фоновую синхронизацию")
        if (email != prefs.getString("email", null)) {
            edit.remove("channel").remove("title").remove("playerAuth")
            activity.stopService(Intent(activity, PlaybackService::class.java))
        }
        edit.apply()
        activity.scheduleSync(true)
        onConnected()
    }
}
