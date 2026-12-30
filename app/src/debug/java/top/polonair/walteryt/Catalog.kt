package top.polonair.walteryt

import androidx.room.withTransaction

internal suspend fun prepareCatalog(db: Library, context: android.content.Context): Account {
    val account = Account("offline-fixture")
    val dao = db.queue()
    db.withTransaction {
        val titles = listOf("Открытие сезона", "Сигнал маяка", "Ночная смена", "Первые лучи").toMutableList()
        if (java.io.File(context.filesDir, "ci-transfer").exists()) titles.add("Тест загрузки")
        dao.add(titles.mapIndexed { i, title ->
            Episode(account.id, "episode-$i", title, "Радиолаборатория", i.toLong(), 90000,
                when (i) {
                    0 -> Section.HISTORY
                    1 -> Section.CURRENT
                    else -> Section.NEXT
                }, heardMs = if (i == 0) 1L else null,
                audioUri = if (i == 4) null else "asset:///signal.wav")
        })
        val other = Episode("another", "episode-1", "Other", "Test", 0, 90000, positionMs = 321)
        dao.add(listOf(other))
        check(dao.read("another").single() == other)
        check(dao.read(account.id).size == titles.size)
    }
    return account
}

// A runner can supply this generated WAV via adb reverse during transfer checks.
internal fun sourceFor(item: Episode, context: android.content.Context? = null): AudioSource? =
    if (item.videoId in setOf("episode-4", "episode-5")) AudioSource(java.net.URL("http://127.0.0.1:8766/signal.wav"),
        1440044, null, "signal-v1") else null

internal fun canResolve(item: Episode) = sourceFor(item) != null
