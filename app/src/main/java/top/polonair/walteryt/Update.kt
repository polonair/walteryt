package top.polonair.walteryt

fun isUpgrade(installed: Long, offered: Long) = offered > installed

data class Release(val code: Long, val name: String, val sdk: Int, val size: Long,
                   val sha256: String, val stable: Boolean) {
    fun available(current: Long, android: Int) = stable && sdk <= android && isUpgrade(current, code)

    fun verifyPackage(id: String, expectedId: String, actualCode: Long, trusted: Boolean) {
        require(id == expectedId) { "Другой идентификатор приложения" }
        require(actualCode == code) { "Неверная версия APK" }
        require(trusted) { "Подпись APK не совпадает" }
    }

    fun save(input: java.io.InputStream, file: java.io.File, progress: (Int) -> Unit) {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        var count = 0L
        var last = -1
        file.outputStream().use { out ->
            val buffer = ByteArray(32768)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                count += n
                require(count <= size) { "Неверный размер APK" }
                digest.update(buffer, 0, n)
                out.write(buffer, 0, n)
                val percent = (100 * count / size).toInt()
                if (percent != last) progress(percent)
                last = percent
            }
        }
        require(count == size) { "Загрузка прервалась" }
        require(digest.digest().joinToString("") { "%02x".format(it) } == sha256) {
            "Контрольная сумма APK не совпадает"
        }
    }
}
