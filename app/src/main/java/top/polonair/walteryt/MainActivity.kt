package top.polonair.walteryt

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.*
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private var accountPanel: AccountPanel? = null
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        accountPanel?.result(requestCode, resultCode, data)
    }
    private val worker = Executors.newSingleThreadExecutor()
    private val installed by lazy { packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES) }
    private val releases = if (BuildConfig.DEBUG) "http://127.0.0.1:8765" else
        "https://github.com/polonair/walteryt/releases"
    private lateinit var message: TextView
    private lateinit var action: Button
    private var pending: Release? = null
    private val apk by lazy { File(cacheDir, "updates/WalterYT.apk") }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val prefs = getSharedPreferences("app", MODE_PRIVATE)
        val first = prefs.getLong("first", System.currentTimeMillis())
        prefs.edit().putLong("first", first).apply()
        val date = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.ROOT).format(Date(first))
        val pad = (24 * resources.displayMetrics.density).toInt()
        val mint = Color.rgb(109, 239, 190)
        val ink = Color.rgb(16, 25, 32)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad * 2, pad, pad * 2)
        }
        fun label(value: String, size: Float, color: Int = Color.WHITE) =
            TextView(this).apply {
                text = value
                textSize = size
                setTextColor(color)
                setPadding(0, 0, 0, pad / 2)
                column.addView(this)
            }
        label("НАСТРОЙКИ   /   ОБНОВЛЕНИЯ", 12f, mint).letterSpacing = .09f
        label("WalterYT", 40f).setTypeface(null, Typeface.BOLD)
        label("Версия ${installed.versionName} · Сборка ${installed.longVersionCode}", 19f)
        label("Первый запуск: $date", 14f, Color.LTGRAY)
        message = label("Обновления WalterYT", 16f).apply {
            setPadding(0, pad, 0, pad)
        }
        action = Button(this).apply {
            isAllCaps = false
            setTextColor(ink)
            background = GradientDrawable().apply { setColor(mint); cornerRadius = pad.toFloat() }
            column.addView(this, -1, pad * 2 + pad / 2)
        }
        column.addView(Button(this).apply {
            text = "Открыть очередь"
            isAllCaps = false
            setOnClickListener { startActivity(Intent(this@MainActivity, QueueActivity::class.java)) }
        })
        if (!BuildConfig.DEBUG) accountPanel = AccountPanel(this, column)
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(ink)
            addView(column)
        })
        ready()
    }

    private fun ready(): Unit = button("Проверить обновления") { checkRelease() }

    private fun button(title: String, click: () -> Unit) {
        action.text = title
        action.isEnabled = true
        action.setOnClickListener { click() }
    }

    private fun ui(block: () -> Unit) = runOnUiThread {
        if (!isDestroyed && !isFinishing) block()
    }

    private fun background(status: String, task: () -> Unit) {
        action.isEnabled = false
        message.text = status
        worker.execute {
            try { task() } catch (e: Exception) {
                ui {
                    message.text = if (e is IllegalArgumentException) e.message
                        else "Не удалось получить обновление. Проверьте соединение и повторите."
                    ready()
                }
            }
        }
    }

    private fun <T> fetch(path: String, read: (java.io.InputStream) -> T): T {
        val connection = URL(releases + path).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "WalterYT/${installed.versionName}")
            return connection.inputStream.use(read)
        } finally { connection.disconnect() }
    }

    private fun checkRelease() = background("Проверяем обновления…") {
        val json = fetch("/latest/download/update.json") {
            val text = it.bufferedReader().readText()
            JSONObject(text)
        }
        val release = Release(json.getLong("versionCode"), json.getString("versionName"),
            json.getInt("minSdk"), json.getLong("size"), json.getString("sha256"), json.getBoolean("stable"))
        require(release.name.matches(Regex("[0-9]+[.][0-9]+[.][0-9]+")) &&
            json.getString("file") == apk.name && release.size in 1L..500_000_000L) { "Некорректное описание выпуска" }
        ui {
            if (release.available(installed.longVersionCode, Build.VERSION.SDK_INT)) {
                message.text = "Доступна версия ${release.name}"
                button("Скачать обновление") { download(release) }
            } else {
                message.text = "Нет доступных обновлений"
                ready()
            }
        }
    }

    private fun download(release: Release) = background("Скачивание 0%") {
        apk.parentFile!!.mkdirs()
        try {
            fetch("/download/v${release.name}/${apk.name}") { input ->
                release.save(input, apk) { percent -> ui { message.text = "Скачивание $percent%" } }
            }
            verify(release)
            ui {
                pending = release
                message.text = "Версия ${release.name} готова к установке"
                button("Установить обновление") { install() }
            }
        } catch (e: Exception) {
            apk.delete()
            throw e
        }
    }

    private fun verify(release: Release) {
        val info = requireNotNull(packageManager.getPackageArchiveInfo(apk.path,
            PackageManager.GET_SIGNING_CERTIFICATES)) { "Повреждённый APK" }
        release.verifyPackage(info.packageName, packageName, info.longVersionCode,
            installed.signingInfo!!.apkContentsSigners.toSet() == info.signingInfo!!.apkContentsSigners.toSet())
        require(info.versionName == release.name && info.applicationInfo!!.minSdkVersion == release.sdk) {
            "Данные APK отличаются от описания"
        }
    }

    private fun install() {
        val release = pending ?: return
        try {
            if (!packageManager.canRequestPackageInstalls()) {
                message.text = "Разрешите установку из WalterYT и вернитесь сюда."
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                return
            }
            verify(release)
            val uri = FileProvider.getUriForFile(this, "$packageName.updates", apk)
            message.text = "Подтвердите установку. При отмене можно повторить."
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: Exception) {
            message.text = "Не удалось открыть установщик. Проверьте обновления ещё раз."
            ready()
        }
    }

    override fun onDestroy() {
        accountPanel?.close()
        worker.shutdownNow()
        super.onDestroy()
    }
}
