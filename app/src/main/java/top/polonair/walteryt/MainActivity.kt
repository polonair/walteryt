package top.polonair.walteryt

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val info = packageManager.getPackageInfo(packageName, 0)
        val prefs = getSharedPreferences("app", MODE_PRIVATE)
        val first = prefs.getLong("first", System.currentTimeMillis())
        prefs.edit().putLong("first", first).apply()
        setContentView(TextView(this).apply {
            text = "WalterYT · ${info.versionName} (${info.longVersionCode})\nПервый запуск: $first"
            gravity = 17
        })
    }
}
