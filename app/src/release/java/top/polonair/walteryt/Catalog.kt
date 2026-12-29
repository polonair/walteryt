package top.polonair.walteryt


internal suspend fun prepareCatalog(db: Library, context: android.content.Context): Account? = context.session.getString("channel", null)?.let { Account(it) }

internal fun canResolve(item: Episode) = item.availability == Availability.AVAILABLE && youtubeLink(item.videoId, 0) != null

internal suspend fun sourceFor(item: Episode, context: android.content.Context): AudioSource =
    PublicAudio.resolver.resolve(item, context.playerSession(item))
