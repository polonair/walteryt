package top.polonair.walteryt


internal suspend fun prepareCatalog(db: Library, context: android.content.Context): Account? = context.session.getString("channel", null)?.let { Account(it) }

internal fun sourceFor(item: Episode): AudioSource? = null
