package com.sendtotv.server.http

import android.os.SystemClock
import com.sendtotv.server.EventBus
import org.json.JSONObject
import java.security.SecureRandom

/**
 * Один управляющий клиент за раз.
 *
 *  - Клиент получает сеанс: POST /api/session {clientId, name} → {token}.
 *    Токен передаётся в заголовке X-Session во всех изменяющих запросах
 *    (загрузка, ссылки, удаление, «показать», плеер, пульт). Чтение (список, превью,
 *    файлы, читалка) доступно всем.
 *  - Одно устройство = один сеанс: повторный запрос с тем же clientId (или с того же IP,
 *    если clientId нет) выдаёт новый токен, а старый (другая вкладка) становится недействительным.
 *  - Пока сеанс активен, другие устройства получают 423 Locked с именем владельца.
 *    Клиент шлёт пинг раз в 5 с; без сигнала 15 с сеанс освобождается сам,
 *    поэтому после отключения одного клиента другой спокойно подключается.
 */
object SessionManager {

    const val TIMEOUT_MS = 15_000L

    data class Holder(val token: String, val clientId: String, val name: String, val ip: String, val since: Long, var lastSeen: Long)

    @Volatile private var holder: Holder? = null
    /** Кто у кого забрал управление: (clientId прежнего владельца, clientId забравшего). */
    @Volatile var lastTakenFrom: Pair<String, String>? = null
    private val random = SecureRandom()

    sealed class Result {
        data class Granted(val token: String) : Result()
        data class Busy(val holder: Holder) : Result()
    }

    @Synchronized
    fun acquire(clientId: String?, name: String?, ip: String, takeover: Boolean = false): Result {
        val now = SystemClock.elapsedRealtime()
        val id = clientId?.takeIf { it.isNotBlank() }?.take(64) ?: "ip:$ip"
        val h = holder
        val free = h == null || now - h.lastSeen > TIMEOUT_MS
        // «Взять управление»: явный перехват по кнопке на клиенте (прежний владелец увидит сообщение
        // и не будет забирать сеанс обратно автоматически)
        if (!free && h!!.clientId != id && !takeover) return Result.Busy(h)
        if (!free && h!!.clientId != id) lastTakenFrom = h.clientId to id
        else if (lastTakenFrom?.first == id) lastTakenFrom = null  // тот, у кого забрали, снова подключился
        val token = ByteArray(18).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val since = if (h != null && h.clientId == id && !free) h.since else now
        holder = Holder(token, id, name?.takeIf { it.isNotBlank() }?.take(60) ?: ip, ip, since, now)
        EventBus.notifySessionChanged()
        return Result.Granted(token)
    }

    /** Проверка токена; заодно продлевает сеанс. */
    @Synchronized
    fun check(token: String?): Boolean {
        val h = holder ?: return false
        if (token == null || token != h.token) return false
        val now = SystemClock.elapsedRealtime()
        if (now - h.lastSeen > TIMEOUT_MS) { holder = null; EventBus.notifySessionChanged(); return false }
        h.lastSeen = now
        return true
    }

    @Synchronized
    fun release(token: String?) {
        if (token != null && holder?.token == token) { holder = null; EventBus.notifySessionChanged() }
    }

    /** Текущий владелец (null — свободно). */
    fun current(): Holder? {
        val h = holder ?: return null
        return if (SystemClock.elapsedRealtime() - h.lastSeen > TIMEOUT_MS) null else h
    }

    /** Управление у [clientId] забрали, и забравший до сих пор управляет. */
    fun wasTakenFrom(clientId: String?): Boolean {
        val t = lastTakenFrom ?: return false
        return clientId != null && t.first == clientId && current()?.clientId == t.second
    }

    fun describe(o: JSONObject = JSONObject()): JSONObject {
        val h = current()
        o.put("busy", h != null)
        if (h != null) {
            o.put("holder", h.name)
            o.put("holderIp", h.ip)
            o.put("sinceSec", (SystemClock.elapsedRealtime() - h.since) / 1000)
        }
        return o
    }
}
