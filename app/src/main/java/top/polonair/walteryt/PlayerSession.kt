package top.polonair.walteryt

import android.content.Context
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await

internal class PlayerSession(
    val id: String,
    private val channel: String,
    private val current: () -> Boolean,
    private val acquire: suspend () -> String?
) {
    fun check(item: Episode) {
        if (item.accountId != channel || !current())
            throw AudioProblem("Сеанс плеера изменился", Refusal.LOGIN)
    }

    suspend fun token(item: Episode): String {
        check(item)
        val value = acquire()
        currentCoroutineContext().ensureActive()
        check(item)
        return value?.takeIf { it.isNotBlank() } ?: throw AudioProblem(
            "Для плеера требуется повторный вход в Google", Refusal.LOGIN)
    }
}

internal fun Context.playerSession(item: Episode): PlayerSession? {
    val prefs = session
    if (!prefs.getBoolean("playerAuth", false)) return null
    val id = prefs.getString("session", null)
    val email = prefs.getString("email", null)
    if (id.isNullOrBlank() || email.isNullOrBlank()) throw AudioProblem("Требуется вход в Google", Refusal.LOGIN)
    return PlayerSession(id, item.accountId, {
        prefs.getBoolean("playerAuth", false) && !prefs.getBoolean("expired", false) &&
            prefs.getString("channel", null) == item.accountId &&
            prefs.getString("session", null) == id && prefs.getString("email", null) == email
    }) {
        try {
            val result = Identity.getAuthorizationClient(applicationContext).authorize(authorization(email)).await()
            if (result.hasResolution()) null else result.accessToken
        } catch (e: ApiException) {
            throw AudioProblem("Авторизация Google · код ${e.statusCode}", Refusal.LOGIN)
        }
    }
}
