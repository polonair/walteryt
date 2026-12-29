package top.polonair.walteryt

import androidx.room.withTransaction

internal suspend fun prepareCatalog(db: Library): Account {
    val account = Account("offline-fixture")
    val dao = db.queue()
    db.withTransaction {
        val titles = listOf("Открытие сезона", "Сигнал маяка", "Ночная смена", "Первые лучи")
        dao.add(titles.mapIndexed { i, title ->
            Episode(account.id, "episode-$i", title, "Радиолаборатория", i.toLong(), 90000,
                when (i) {
                    0 -> Section.HISTORY
                    1 -> Section.CURRENT
                    else -> Section.NEXT
                }, heardMs = if (i == 0) 1L else null,
                audioUri = "asset:///signal.wav")
        })
        val other = Episode("another", "episode-1", "Other", "Test", 0, 90000, positionMs = 321)
        dao.add(listOf(other))
        check(dao.read("another").single() == other)
        check(dao.read(account.id).size == titles.size)
    }
    return account
}
