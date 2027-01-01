package top.polonair.walteryt

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.Instant

internal object DownloadLog {
    private fun prefs(context: Context) = context.getSharedPreferences("download-log", Context.MODE_PRIVATE)

    // Keep only structured events. Never store response bodies, URLs or exception messages.
    @Synchronized fun add(context: Context, event: String) {
        val store = prefs(context)
        val rows = store.getString("rows", "").orEmpty().lines().takeLast(99)
        store.edit().putString("rows", (rows + "${Instant.now()} $event").joinToString("\n").trim()).apply()
    }

    fun show(activity: Activity) {
        val store = prefs(activity)
        val rows = store.getString("rows", "").orEmpty()
        val report = "WalterYT ${BuildConfig.VERSION_NAME} · Android ${Build.VERSION.SDK_INT}\n" +
            "UTC · запуск · режим · сеть · код выпуска · событие · сроки (Unix ms)\n" +
            rows.ifEmpty { "Журнал пока пуст" }
        AlertDialog.Builder(activity).setTitle("Журнал загрузок").setMessage(report)
            .setPositiveButton("Поделиться") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                activity.startActivity(Intent.createChooser(send, "Отправить журнал"))
            }
            .setNeutralButton("Очистить") { _, _ -> store.edit().clear().apply() }
            .setNegativeButton("Закрыть", null).show()
    }
}
