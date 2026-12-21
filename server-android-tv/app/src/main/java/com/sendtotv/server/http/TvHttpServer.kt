package com.sendtotv.server.http

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.sendtotv.server.BuildConfig
import com.sendtotv.server.Category
import com.sendtotv.server.EventBus
import com.sendtotv.server.RemoteCommand
import com.sendtotv.server.SandboxStore
import com.sendtotv.server.browser.BrowserActivity
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.net.URLEncoder

/**
 * HTTP-сервер песочницы. Порт по умолчанию 8570.
 * Отдаёт API (/api/...) и встроенный веб-клиент (/, /index.html).
 */
class TvHttpServer(
    private val context: Context,
    private val store: SandboxStore,
    port: Int = 8570
) : NanoHTTPD(port) {

    private val startedAt = SystemClock.elapsedRealtime()

    private val transfers = java.util.concurrent.atomic.AtomicInteger()
    val receiving: Boolean get() = transfers.get() > 0

    override fun serve(session: IHTTPSession): Response {
        val upload = session.uri == "/api/upload" || session.uri == "/api/upload/stream"
        if (upload && !com.sendtotv.server.App.isVisible && !com.sendtotv.server.Prefs.runInBackground)
            return jsonError(Response.Status.CONFLICT, "SendToTV is not on screen: open it on the TV").closing()
        if (upload) transfers.incrementAndGet()
        val resp = try {
            route(session)
        } catch (e: ResponseException) {
            jsonError(e.status, e.message ?: "error")
        } catch (e: SandboxStore.UnsupportedTypeException) {
            jsonError(Response.Status.UNSUPPORTED_MEDIA_TYPE, e.message ?: "unsupported")
        } catch (e: java.io.EOFException) {
            jsonError(Response.Status.BAD_REQUEST, "upload interrupted").closing()
        } catch (e: Exception) {
            android.util.Log.e("SendToTV", "Request failed", e)
            jsonError(Response.Status.INTERNAL_ERROR, "internal error")
        } finally {
            if (upload) transfers.decrementAndGet()
        }
        return resp
    }

    private fun route(session: IHTTPSession): Response {
        val uri = session.uri
        val method = session.method

        if (method == Method.OPTIONS) {
            // CORS preflight (DELETE / JSON POST из сторонних origin)
            return newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, "")
        }

        if (!uri.startsWith("/api/")) return serveWebClient(uri)

        // ----- сеанс управления (один клиент за раз) -----
        val ip = session.headers["remote-addr"] ?: session.headers["http-client-ip"] ?: "?"
        if (uri == "/api/session") {
            return when (method) {
                Method.POST -> acquireSession(session, ip)
                Method.DELETE -> { SessionManager.release(session.headers["x-session"]); jsonOk(SessionManager.describe()) }
                Method.GET -> {
                    val valid = SessionManager.check(session.headers["x-session"])
                    val h = SessionManager.current()
                    jsonOk(SessionManager.describe().put("valid", valid)
                        .put("sameDevice", h != null && h.clientId == session.headers["x-client"])
                        .put("takenOver", !valid && SessionManager.wasTakenFrom(session.headers["x-client"])))
                }
                else -> jsonError(Response.Status.METHOD_NOT_ALLOWED, "not allowed")
            }
        }
        val readOnly = method == Method.GET || method == Method.HEAD
        if (!readOnly && store.migrating) {
            return jsonError(Response.Status.SERVICE_UNAVAILABLE, "TV storage is being moved, try again in a minute").closing()
        }
        if (!readOnly && !SessionManager.check(session.headers["x-session"])) {
            // тело запроса не читали — закрываем соединение, чтобы остаток не разобрался как запрос
            val busy = SessionManager.current() != null
            val o = SessionManager.describe(JSONObject().put("error",
                if (busy) "TV is controlled by another device" else "session required"))
            return jsonOk(o, if (busy) LOCKED else Response.Status.UNAUTHORIZED).closing()
        }

        val fileMatch = Regex("^/api/files/([A-Za-z0-9_-]+)(?:/(raw|thumb|show))?/?$").find(uri)
        if (fileMatch != null) {
            val id = fileMatch.groupValues[1]
            val action = fileMatch.groupValues[2]
            val isGet = method == Method.GET || method == Method.HEAD
            return when {
                action == "raw" && isGet -> serveRaw(session, id)
                action == "thumb" && isGet -> serveThumb(id)
                action == "show" && method == Method.POST -> showOnTv(session, id)
                action.isEmpty() && isGet -> store.find(id)?.let { jsonOk(it.toJson(forClient = true)) } ?: notFound()
                action.isEmpty() && method == Method.DELETE -> deleteItem(id)
                else -> jsonError(Response.Status.METHOD_NOT_ALLOWED, "not allowed")
            }
        }

        return when {
            uri == "/api/status" && method == Method.GET -> status()
            uri == "/api/files" && method == Method.GET -> listFiles(session)
            uri == "/api/files" && method == Method.DELETE -> clearCategory(session)
            uri == "/api/upload" && method == Method.POST -> upload(session)
            uri == "/api/upload/stream" && (method == Method.POST || method == Method.PUT) -> uploadStream(session)
            uri == "/api/links" && method == Method.POST -> addLink(session)
            uri == "/api/remote" && method == Method.POST -> remote(session)
            uri == "/api/player" && method == Method.GET -> jsonOk(com.sendtotv.server.player.MediaRemote.state())
            uri == "/api/player" && method == Method.POST -> playerCommand(session)
            else -> jsonError(Response.Status.NOT_FOUND, "unknown endpoint")
        }
    }

    // ---------- API ----------

    private fun acquireSession(session: IHTTPSession, ip: String): Response {
        val j = readJsonBody(session) ?: JSONObject()
        return when (val r = SessionManager.acquire(j.optString("clientId", ""), j.optString("name", ""), ip, j.optBoolean("takeover", false))) {
            is SessionManager.Result.Granted -> jsonOk(SessionManager.describe().put("token", r.token).put("timeoutMs", SessionManager.TIMEOUT_MS))
            is SessionManager.Result.Busy -> jsonOk(SessionManager.describe().put("error", "TV is controlled by another device"), LOCKED)
        }
    }

    private fun status(): Response {
        val o = JSONObject()
        o.put("session", SessionManager.describe())
        o.put("name", com.sendtotv.server.Prefs.deviceName)
        o.put("version", BuildConfig.VERSION_NAME)
        o.put("uptimeSec", (SystemClock.elapsedRealtime() - startedAt) / 1000)
        o.put("freeSpaceMb", store.freeSpaceMb())
        o.put("usedBytes", store.usedBytes())
        o.put("browserOpen", BrowserActivity.isOpen)
        o.put("language", com.sendtotv.server.Prefs.languageCode)
        o.put("screensaver", com.sendtotv.server.IdleScreen.active)
        o.put("visible", com.sendtotv.server.Navigator.canShow())
        o.put("background", com.sendtotv.server.Prefs.runInBackground)
        val c = JSONObject()
        store.counts().forEach { (k, v) -> c.put(k, v) }
        o.put("counts", c)
        o.put("categories", JSONArray(Category.entries.map { it.dirName }))
        return jsonOk(o)
    }

    private fun listFiles(session: IHTTPSession): Response {
        val cat = Category.fromApi(session.parms["category"])
        val arr = JSONArray()
        store.list(cat).forEach { arr.put(it.toJson(forClient = true)) }
        return jsonOk(JSONObject().put("items", arr))
    }

    /** multipart/form-data (совместимость с v1). Имя файла лучше передавать в ?name= (UTF-8). */
    private fun upload(session: IHTTPSession): Response {
        val files = HashMap<String, String>()
        session.parseBody(files)
        val tempPath = files["file"] ?: return jsonError(Response.Status.BAD_REQUEST, "field 'file' is required")
        // NanoHTTPD декодирует заголовки частей multipart как US-ASCII → кириллица в filename
        // превращается в «?». Поэтому приоритет у ?name=, который декодируется как UTF-8.
        val fileName = session.parms["name"]?.takeIf { it.isNotBlank() } ?: session.parms["file"] ?: "file"
        if (store.isSubtitle(fileName)) {
            val f = File(tempPath)
            return subtitleResponse(fileName, f.inputStream().use { store.addSubtitle(it, -1, fileName) })
        }
        val forced = Category.fromApi(session.parms["category"])
        val item = store.addFile(File(tempPath), fileName, guessMime(fileName), forced)
        return jsonOk(item.toJson(forClient = true), Response.Status.CREATED)
    }

    /**
     * Потоковая загрузка: тело запроса = содержимое файла, имя в ?name=.
     * Без промежуточного буфера NanoHTTPD (который ограничен 2 ГБ из-за mmap) и без лишних копий.
     */
    private fun uploadStream(session: IHTTPSession): Response {
        val name = session.parms["name"]?.takeIf { it.isNotBlank() }
            ?: return jsonError(Response.Status.BAD_REQUEST, "query parameter 'name' is required")
        val length = session.headers["content-length"]?.toLongOrNull()
            ?: return jsonError(Response.Status.LENGTH_REQUIRED, "Content-Length is required")
        if (length <= 0) return jsonError(Response.Status.BAD_REQUEST, "empty upload").closing()
        if (store.isSubtitle(name)) return subtitleResponse(name, store.addSubtitle(session.inputStream, length, name))
        val forced = Category.fromApi(session.parms["category"])
        val mime = guessMime(name)
        // Отказываем до чтения тела — не гоняем гигабайты зря. Тело не прочитано,
        // поэтому соединение нужно закрыть (иначе keep-alive разберёт остаток как запрос).
        if (forced == null && Category.forMime(mime) == null) {
            return jsonError(Response.Status.UNSUPPORTED_MEDIA_TYPE, "unsupported file type: $name").closing()
        }
        if (length > store.freeSpaceMb() * 1024 * 1024) {
            return jsonError(Response.Status.PAYLOAD_TOO_LARGE, "not enough space on TV").closing()
        }
        val folder = session.parms["folder"]?.takeIf { it.isNotBlank() }
        if (folder != null && (folder.length > 512 || folder.any { it.isISOControl() || it == '\\' } ||
                folder.split('/').any { it.isBlank() || it == "." || it == ".." })) {
            return jsonError(Response.Status.BAD_REQUEST, "invalid folder").closing()
        }
        val item = store.addStream(session.inputStream, length, name, mime, forced, folder)
        return jsonOk(item.toJson(forClient = true), Response.Status.CREATED)
    }

    private fun subtitleResponse(name: String, videos: List<com.sendtotv.server.SandboxItem>): Response {
        val o = JSONObject().put("subtitle", name).put("attachedTo", JSONArray(videos.map { it.name }))
        return jsonOk(o, Response.Status.CREATED)
    }

    /**
     * Тело JSON читаем сами и всегда как UTF-8: NanoHTTPD.parseBody декодирует его по charset
     * из Content-Type, а браузеры шлют «application/json» без charset → кириллица портилась
     * (имя устройства, текст с пульта, название ссылки). Найдено на реальном ТВ.
     */
    private fun readJsonBody(session: IHTTPSession): JSONObject? {
        val len = session.headers["content-length"]?.toLongOrNull() ?: return null
        if (len <= 0 || len > 1_000_000) return null
        val buf = ByteArray(len.toInt())
        var off = 0
        val input = session.inputStream
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) break
            off += n
        }
        return try { JSONObject(String(buf, 0, off, Charsets.UTF_8)) } catch (e: Exception) { null }
    }

    private fun addLink(session: IHTTPSession): Response {
        val json = readJsonBody(session) ?: return jsonError(Response.Status.BAD_REQUEST, "JSON body required")
        var url = json.optString("url", "").trim()
        if (!url.contains("://") && Regex("^[\\w.-]+\\.[a-z]{2,}(/.*)?$", RegexOption.IGNORE_CASE).matches(url)) {
            url = "https://$url"  // «youtube.com/...» без схемы
        }
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            return jsonError(Response.Status.BAD_REQUEST, "url must start with http:// or https://")
        }
        val name = if (json.isNull("name")) null else json.optString("name", "")
        if (json.optBoolean("openNow", false) && !com.sendtotv.server.Navigator.canShow())
            return jsonError(Response.Status.CONFLICT, "SendToTV is not on screen: open it on the TV")
        val item = store.addLink(url, name)
        if (json.optBoolean("openNow", false)) EventBus.requestShow(item.id)
        return jsonOk(item.toJson(forClient = true), Response.Status.CREATED)
    }

    private fun deleteItem(id: String): Response =
        if (store.delete(id)) newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, "")
        else notFound()

    private fun clearCategory(session: IHTTPSession): Response {
        val raw = session.parms["category"] ?: return jsonError(Response.Status.BAD_REQUEST, "category is required")
        val cat = if (raw == "all") null else Category.fromApi(raw)
            ?: return jsonError(Response.Status.BAD_REQUEST, "unknown category")
        store.clearCategory(cat)
        return newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, "")
    }

    private fun showOnTv(session: IHTTPSession, id: String): Response {
        val item = store.find(id) ?: return notFound()
        val player = readJsonBody(session)?.optString("player", "")?.takeIf { it == "exo" || it == "vlc" }
        // Android 10+ не даёт открыть экран, пока приложение свёрнуто, — говорим об этом честно
        if (!com.sendtotv.server.Navigator.canShow()) {
            return jsonError(Response.Status.CONFLICT, "SendToTV is not on screen: open it on the TV")
        }
        EventBus.requestShow(item.id, player)
        return jsonOk(JSONObject().put("ok", true))
    }

    private fun remote(session: IHTTPSession): Response {
        val j = readJsonBody(session) ?: return jsonError(Response.Status.BAD_REQUEST, "JSON body required")
        if (!com.sendtotv.server.Navigator.canShow())
            return jsonError(Response.Status.CONFLICT, "SendToTV is not on screen: open it on the TV")
        val cmd = when (j.optString("type")) {
            "move" -> RemoteCommand.Move(j.optDouble("dx", 0.0).toFloat(), j.optDouble("dy", 0.0).toFloat())
            "scroll" -> RemoteCommand.Scroll(j.optDouble("dx", 0.0).toFloat(), j.optDouble("dy", 0.0).toFloat())
            "click" -> RemoteCommand.Click
            "down" -> RemoteCommand.Down
            "up" -> RemoteCommand.Up
            "longpress" -> RemoteCommand.LongPress
            "text" -> RemoteCommand.Text(j.optString("text", ""))
            "key" -> RemoteCommand.Key(j.optString("key", ""))
            "open" -> {
                // открыть браузер с адресом без сохранения ссылки в песочнице
                val url = j.optString("url", "")
                if (url.isBlank()) return jsonError(Response.Status.BAD_REQUEST, "url is required")
                BrowserActivity.openFromRemote(url)
                return jsonOk(JSONObject().put("ok", true))
            }
            else -> return jsonError(Response.Status.BAD_REQUEST, "unknown command")
        }
        if (!BrowserActivity.isOpen) {
            // Вне браузера тачпад работает как пульт: свайпы = стрелки, касание = OK, «назад»
            if (cmd is RemoteCommand.Key && com.sendtotv.server.Navigator.injectKey(cmd.key)) {
                return jsonOk(JSONObject().put("ok", true).put("mode", "dpad"))
            }
            return jsonError(Response.Status.CONFLICT, "browser is not open on TV")
        }
        EventBus.remote.tryEmit(cmd)
        return jsonOk(JSONObject().put("ok", true))
    }

    private fun playerCommand(session: IHTTPSession): Response {
        val j = readJsonBody(session) ?: return jsonError(Response.Status.BAD_REQUEST, "JSON body required")
        val action = j.optString("action")
        if (action.isEmpty()) return jsonError(Response.Status.BAD_REQUEST, "action is required")
        if (action == "home") {
            if (!com.sendtotv.server.Navigator.canShow())
                return jsonError(Response.Status.CONFLICT, "SendToTV is not on screen: open it on the TV")
            // закрыть всё открытое на ТВ и вернуться на главный экран
            com.sendtotv.server.App.main.post { com.sendtotv.server.Navigator.goHome() }
            return jsonOk(JSONObject().put("active", false))
        }
        val ok = com.sendtotv.server.player.MediaRemote.command(context, action, j.optLong("value", 0L))
        if (!ok) return jsonError(Response.Status.CONFLICT, "nothing is playing on TV")
        if (action == "stop") return jsonOk(JSONObject().put("active", false))
        return jsonOk(com.sendtotv.server.player.MediaRemote.state())
    }

    private fun serveThumb(id: String): Response {
        val f = store.thumbFile(id)
        if (!f.exists()) return notFound()
        return newFixedLengthResponse(Response.Status.OK, "image/jpeg", FileInputStream(f), f.length()).apply {
            // id уникален и неизменен, но превью ссылки может появиться позже — кэш короткий
            addHeader("Cache-Control", "max-age=60")
        }
    }

    private fun serveRaw(session: IHTTPSession, id: String): Response {
        val item = store.find(id) ?: return notFound()
        if (item.url != null) return jsonError(Response.Status.BAD_REQUEST, "link item has no raw content")
        val file = store.fileFor(item)
        if (!file.exists()) return jsonError(Response.Status.NOT_FOUND, "file missing")
        val mime = item.mime ?: guessMime(item.name)
        val total = file.length()
        val head = session.method == Method.HEAD

        fun withCommon(r: Response): Response {
            r.addHeader("Accept-Ranges", "bytes")
            if (session.parms["download"] != null) {
                val enc = URLEncoder.encode(item.name, "UTF-8").replace("+", "%20")
                r.addHeader("Content-Disposition", "attachment; filename*=UTF-8''$enc")
            }
            return r
        }

        val range = session.headers["range"]?.trim()
        if (range != null && range.startsWith("bytes=") && total > 0) {
            val spec = range.removePrefix("bytes=").substringBefore(",").trim()
            val startStr = spec.substringBefore("-").trim()
            val endStr = spec.substringAfter("-", "").trim()
            val start: Long
            val end: Long
            if (startStr.isEmpty()) {
                // суффиксный диапазон: последние N байт
                val n = endStr.toLongOrNull() ?: return rangeNotSatisfiable(total)
                start = maxOf(0L, total - n); end = total - 1
            } else {
                start = startStr.toLongOrNull() ?: return rangeNotSatisfiable(total)
                end = (endStr.toLongOrNull() ?: (total - 1)).coerceAtMost(total - 1)
            }
            if (start >= total || start > end) return rangeNotSatisfiable(total)
            val len = end - start + 1
            val resp = if (head) {
                newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, mime, "").also { it.addHeader("Content-Length", len.toString()) }
            } else {
                val stream = FileInputStream(file)
                stream.channel.position(start)  // skip() может пропустить меньше, чем просили
                newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, mime, stream, len)
            }
            resp.addHeader("Content-Range", "bytes $start-$end/$total")
            return withCommon(resp)
        }

        val resp = if (head) {
            newFixedLengthResponse(Response.Status.OK, mime, "").also { it.addHeader("Content-Length", total.toString()) }
        } else {
            newFixedLengthResponse(Response.Status.OK, mime, FileInputStream(file), total)
        }
        return withCommon(resp)
    }

    private fun rangeNotSatisfiable(total: Long): Response =
        newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "").apply {
            addHeader("Content-Range", "bytes */$total")
        }

    // ---------- веб-клиент ----------

    private fun serveWebClient(uri: String): Response {
        if (uri.contains("..")) return notFound()
        val original = when (uri) {
            "/", "/index.html" -> "web/index.html"
            else -> "web" + uri
        }
        val assetPath = if (com.sendtotv.server.Prefs.languageCode == "en" &&
            original in setOf("web/index.html", "web/app.js", "web/start.html", "web/viewer.js", "web/viewer.html"))
            original.replaceFirst("web/", "web-en/") else original
        return try {
            // available() у сжатых assets не равен длине файла — читаем целиком
            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            val mime = when (assetPath.substringAfterLast('.', "")) {
                "html" -> "text/html; charset=utf-8"
                "css" -> "text/css; charset=utf-8"
                "js" -> "application/javascript; charset=utf-8"
                "png" -> "image/png"
                "svg" -> "image/svg+xml"
                "ico" -> "image/x-icon"
                "json" -> "application/json"
                else -> "application/octet-stream"
            }
            newFixedLengthResponse(Response.Status.OK, mime, bytes.inputStream(), bytes.size.toLong()).apply {
                addHeader("Cache-Control", "no-cache")
            }
        } catch (e: Exception) {
            notFound()
        }
    }

    // ---------- helpers ----------

    private fun deviceName(): String =
        try { Settings.Global.getString(context.contentResolver, "device_name") } catch (e: Exception) { null }
            ?.takeIf { it.isNotBlank() } ?: Build.MODEL ?: "Android TV"

    private fun Response.closing(): Response = apply { addHeader("Connection", "close") }

    private fun notFound() = jsonError(Response.Status.NOT_FOUND, "not found")

    private fun jsonOk(o: JSONObject, status: Response.IStatus = Response.Status.OK): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", o.toString()).apply {
            addHeader("Cache-Control", "no-store")
        }

    private fun jsonError(status: Response.IStatus, message: String): Response =
        jsonOk(JSONObject().put("error", message), status)

    companion object {
        /** 423 Locked — в enum NanoHTTPD его нет. */
        private val LOCKED = object : Response.IStatus {
            override fun getDescription() = "423 Locked"
            override fun getRequestStatus() = 423
        }

        fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg", "jfif" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "avif" -> "image/avif"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "avi" -> "video/x-msvideo"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "ts", "mts", "m2ts" -> "video/mp2t"
            "3gp" -> "video/3gpp"
            "wmv" -> "video/x-ms-wmv"
            "flv" -> "video/x-flv"
            "mpg", "mpeg" -> "video/mpeg"
            "mp3" -> "audio/mpeg"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "wav" -> "audio/wav"
            "m4a" -> "audio/mp4"
            "wma" -> "audio/x-ms-wma"
            "mka" -> "audio/x-matroska"
            "apk" -> Category.MIME_APK
            "pdf" -> "application/pdf"
            "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xls" -> "application/vnd.ms-excel"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "ppt" -> "application/vnd.ms-powerpoint"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "odt" -> "application/vnd.oasis.opendocument.text"
            "ods" -> "application/vnd.oasis.opendocument.spreadsheet"
            "odp" -> "application/vnd.oasis.opendocument.presentation"
            "rtf" -> "application/rtf"
            "epub" -> "application/epub+zip"
            "fb2" -> "application/x-fictionbook+xml"
            "txt", "log", "ini", "conf", "nfo" -> "text/plain"
            "md", "markdown" -> "text/markdown"
            "csv" -> "text/csv"
            "tsv" -> "text/tab-separated-values"
            "json" -> "application/json"
            "xml" -> "text/xml"
            "htm", "html" -> "text/html"
            "srt" -> "application/x-subrip"
            "vtt" -> "text/vtt-subtitle"
            "ass", "ssa" -> "text/x-ssa-subtitle"
            "svg" -> "image/svg+xml"
            else -> "application/octet-stream"
        }
    }
}
