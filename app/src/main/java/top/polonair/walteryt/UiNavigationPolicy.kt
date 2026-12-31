package top.polonair.walteryt

internal fun shouldOpenQueueOnLaunch(isDebugBuild: Boolean, hasSavedSession: Boolean, showingSettings: Boolean) =
    !isDebugBuild && hasSavedSession && !showingSettings

internal fun artworkResponseMatches(currentVideoId: String?, responseVideoId: String) = currentVideoId == responseVideoId
