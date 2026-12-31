package top.polonair.walteryt

import androidx.room.withTransaction

internal suspend fun prepareCatalog(db: Library, context: android.content.Context): Account {
    val account = Account("offline-fixture")
    val dao = db.queue()
    db.withTransaction {
        if (dao.read(account.id).isEmpty()) {
            val titles = listOf(
                "Открытие сезона", "Сигнал маяка", "Ночная смена", "Первые лучи",
                "Тихие улицы", "Как устроена память", "Радионочь", "История одного острова",
                "Почему города растут у воды", "Длинный разговор о науке, людях и неожиданных открытиях",
                "Поезда после полуночи", "Полевые записи", "Шум северного леса", "Три способа увидеть больше",
                "Медленный маршрут домой", "Наблюдения за звёздами", "Письма из маленького города",
                "Как меняется берег", "Один день на маяке", "Слова и их история", "Записки путешественника"
            ).toMutableList().apply { add(4, "Тест загрузки") }
            dao.add(titles.mapIndexed { i, title ->
                val id = when (i) {
                    1 -> "0123456789a"
                    2 -> "night000001"
                    else -> "episode-$i"
                }
                Episode(account.id, id, title, "Радиолаборатория", i.toLong(), if (i <= 5) 90000 else (15 + i) * 1000L,
                    when (i) {
                        0 -> Section.HISTORY
                        1 -> Section.CURRENT
                        else -> Section.NEXT
                    }, heardMs = if (i == 0) 1L else null,
                    audioUri = if (i == 4) null else "asset:///signal.wav")
            })
        }
        val other = Episode("another", "episode-1", "Other", "Test", 0, 90000, positionMs = 321)
        dao.add(listOf(other))
        check(dao.read("another").single() == other)
        check(dao.read(account.id).isNotEmpty())
    }
    return account
}

// A runner can supply this generated WAV via adb reverse during transfer checks.
internal fun sourceFor(item: Episode, context: android.content.Context? = null): AudioSource? =
    if (item.videoId in setOf("episode-4", "episode-5")) AudioSource(java.net.URL("http://127.0.0.1:8766/signal.wav"),
        1440044, null, "signal-v1") else null

internal fun canResolve(item: Episode) = sourceFor(item) != null
