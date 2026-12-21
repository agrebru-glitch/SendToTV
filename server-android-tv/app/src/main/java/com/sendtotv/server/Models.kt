package com.sendtotv.server

import kotlinx.coroutines.flow.MutableSharedFlow
import org.json.JSONObject

/** Категории песочницы. */
enum class Category(val dirName: String, val titleRes: Int) {
    PHOTOS("photos", R.string.category_photos),
    VIDEOS("videos", R.string.category_videos),
    AUDIO("audio", R.string.category_audio),
    DOCS("documents", R.string.category_docs),
    APPS("apps", R.string.category_apps),
    LINKS("links", R.string.category_links);

    companion object {
        fun fromApi(value: String?): Category? =
            entries.firstOrNull { it.dirName == value?.lowercase() }

        fun apiName(c: Category): String = c.dirName

        /** null — тип не поддерживается. */
        fun forMime(mime: String?): Category? = when {
            mime == null -> null
            mime.startsWith("image/") -> PHOTOS
            mime.startsWith("video/") -> VIDEOS
            mime.startsWith("audio/") -> AUDIO
            mime == MIME_APK -> APPS
            isDocument(mime) -> DOCS
            else -> null
        }

        const val MIME_APK = "application/vnd.android.package-archive"

        fun isDocument(mime: String): Boolean =
            mime.startsWith("text/") || mime == "application/pdf" || mime == "application/json" ||
                mime == "application/rtf" || mime == "application/msword" || mime == "application/vnd.ms-excel" ||
                mime == "application/vnd.ms-powerpoint" || mime == "application/epub+zip" ||
                mime == "application/x-fictionbook+xml" ||
                mime.startsWith("application/vnd.openxmlformats-officedocument") ||
                mime.startsWith("application/vnd.oasis.opendocument")
    }
}

data class SandboxItem(
    val id: String,
    val category: Category,
    val name: String,
    val sizeBytes: Long = 0L,
    val mime: String? = null,
    val addedAt: String,
    val addedAtMs: Long = 0L,
    val url: String? = null,
    /** Человекочитаемый заголовок (название APK, заголовок страницы, тег трека). */
    val title: String? = null,
    /** Доп. сведения: версия APK, исполнитель, домен ссылки, длительность. */
    val subtitle: String? = null,
    val packageName: String? = null,
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    // Display path only. Never resolve a client-supplied folder against storage.
    val folder: String? = null,
    val hasThumb: Boolean = false
) {
    val displayName: String get() = title?.takeIf { it.isNotBlank() } ?: name

    val localizedSubtitle: String? get() {
        val s = subtitle ?: return null
        if (Prefs.languageCode != "en") return s
        return when (category) {
            Category.DOCS -> s.replace("Презентация", "Presentation").replace("слайд.", "slides")
                .replace("Таблица", "Spreadsheet").replace("листов:", "sheets:")
                .replace("стр.", "pages").replace("Текст", "Text").replace("Книга", "Book")
            Category.APPS -> if (s == "APK • не удалось прочитать") "APK • unreadable" else s
            else -> s
        }
    }

    fun toJson(forClient: Boolean = false): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("category", Category.apiName(category))
        o.put("name", name)
        folder?.let { o.put("folder", it) }
        o.put("addedAt", addedAt)
        o.put("addedAtMs", addedAtMs)
        if (title != null) o.put("title", title)
        if (subtitle != null) o.put("subtitle", if (forClient) localizedSubtitle else subtitle)
        if (packageName != null) o.put("packageName", packageName)
        if (durationMs > 0) o.put("durationMs", durationMs)
        if (width > 0) { o.put("width", width); o.put("height", height) }
        o.put("hasThumb", hasThumb)
        if (hasThumb) o.put("thumbUrl", "/api/files/$id/thumb")
        if (url != null) {
            o.put("url", url)
        } else {
            o.put("sizeBytes", sizeBytes)
            o.put("mime", mime ?: JSONObject.NULL)
            o.put("rawUrl", "/api/files/$id/raw")
        }
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): SandboxItem {
            val cat = Category.fromApi(o.optString("category")) ?: Category.VIDEOS
            fun str(k: String): String? = if (o.has(k) && !o.isNull(k)) o.getString(k) else null
            return SandboxItem(
                id = o.getString("id"),
                category = cat,
                name = o.getString("name"),
                folder = str("folder"),
                sizeBytes = o.optLong("sizeBytes", 0L),
                mime = str("mime"),
                addedAt = o.optString("addedAt", ""),
                addedAtMs = o.optLong("addedAtMs", 0L),
                url = str("url"),
                title = str("title"),
                subtitle = str("subtitle"),
                packageName = str("packageName"),
                durationMs = o.optLong("durationMs", 0L),
                width = o.optInt("width", 0),
                height = o.optInt("height", 0),
                // старые индексы (v1.0) не знали поля hasThumb — считаем, что миниатюра может быть
                hasThumb = o.optBoolean("hasThumb", cat == Category.PHOTOS || cat == Category.VIDEOS)
            )
        }
    }
}

/** Команды удалённого управления браузером ТВ (из веб-клиента / Flutter). */
sealed class RemoteCommand {
    data class Move(val dx: Float, val dy: Float) : RemoteCommand()
    data class Scroll(val dx: Float, val dy: Float) : RemoteCommand()
    data object Click : RemoteCommand()
    /** Нажать/отпустить (перетаскивание, выделение текста). */
    data object Down : RemoteCommand()
    data object Up : RemoteCommand()
    /** Долгое нажатие = «правый клик» (контекстное меню, выделение). */
    data object LongPress : RemoteCommand()
    data class Text(val text: String) : RemoteCommand()
    data class Key(val key: String) : RemoteCommand()
}

/** Простая шина событий между HTTP-сервером и UI. */
object EventBus {
    data class ShowRequest(val id: String, val player: String?)

    val showRequests = MutableSharedFlow<ShowRequest>(extraBufferCapacity = 8)
    val listChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val itemAdded = MutableSharedFlow<SandboxItem>(extraBufferCapacity = 8)
    val remote = MutableSharedFlow<RemoteCommand>(extraBufferCapacity = 64)
    val sessionChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    /** Приём файла: received = -2 — ошибка, -1 — передача завершена, идёт подготовка превью. */
    data class Incoming(val name: String, val received: Long, val total: Long)
    val incoming = MutableSharedFlow<Incoming>(extraBufferCapacity = 16)

    fun requestShow(id: String, player: String? = null) { showRequests.tryEmit(ShowRequest(id, player)) }
    fun notifyListChanged() { listChanged.tryEmit(Unit) }
    fun notifyItemAdded(item: SandboxItem) { itemAdded.tryEmit(item) }
    fun notifySessionChanged() { sessionChanged.tryEmit(Unit) }
}
