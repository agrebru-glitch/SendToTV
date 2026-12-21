package com.sendtotv.server

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Песочница-файловая система: файлы по категориям + индекс index.json.
 *
 * Один экземпляр на процесс ([get]) — раньше у сервиса и каждой Activity был свой
 * экземпляр со своим @Synchronized-замком, и параллельные записи в index.json
 * могли затирать друг друга. Индекс держится в памяти и пишется атомарно.
 */
class SandboxStore private constructor(context: Context) {

    private val appContext = context.applicationContext
    /** Папка песочницы: по умолчанию внутренняя память приложения (как в v1.0), можно перенести на USB/SD. */
    @Volatile var root: File = StorageLocations.resolve(appContext, Prefs.sandboxPath)
        private set
    private val thumbsDir get() = File(root, "thumbs")
    private val incomingDir get() = File(root, ".incoming")
    private val indexFile get() = File(root, "index.json")
    private val subsDir get() = File(root, "subs")

    /** Идёт перенос папки — запись временно запрещена (сервер отвечает 503). */
    @Volatile var migrating = false
        private set
    private val lock = Any()
    private val items = ArrayList<SandboxItem>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "sandbox-previews").apply { isDaemon = true } }

    init {
        prepareDirs()
        loadIndex()
    }

    private fun prepareDirs() {
        Category.entries.forEach { File(root, it.dirName).mkdirs() }
        thumbsDir.mkdirs()
        subsDir.mkdirs()
        incomingDir.deleteRecursively()  // недокачанные файлы прошлых сессий
        incomingDir.mkdirs()
    }

    // ---------- перенос песочницы ----------

    /**
     * Переносит все файлы, превью, субтитры и индекс в [target]/sandbox.
     * Порядок: проверка места → копирование с проверкой размеров → переключение → удаление старого.
     * При ошибке старая папка остаётся рабочей, недокопированное удаляется.
     * [progress] получает (скопировано байт, всего байт).
     */
    fun migrateTo(target: File, progress: (Long, Long) -> Unit) {
        val newRoot = File(target, "sandbox")
        val oldRoot = root
        if (newRoot.canonicalPath == oldRoot.canonicalPath) return
        synchronized(lock) { migrating = true }
        try {
            val files = oldRoot.walkTopDown().filter { it.isFile && !it.path.contains("${File.separator}.incoming") }.toList()
            val total = files.sumOf { it.length() }
            newRoot.mkdirs()
            if (newRoot.usableSpace < total + 50L * 1024 * 1024) throw IllegalStateException("not enough space")
            var done = 0L
            val buf = ByteArray(1024 * 1024)
            for (f in files) {
                val dest = File(newRoot, f.relativeTo(oldRoot).path)
                dest.parentFile?.mkdirs()
                f.inputStream().use { input -> dest.outputStream().use { out ->
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); done += n
                        progress(done, total)
                    }
                } }
                if (dest.length() != f.length()) throw IllegalStateException("copy verification failed: ${f.name}")
            }
            synchronized(lock) {
                root = newRoot
                Prefs.sandboxPath = target.absolutePath
                prepareDirs()
            }
            oldRoot.deleteRecursively()
        } catch (e: Exception) {
            if (root != newRoot) newRoot.deleteRecursively()
            throw e
        } finally {
            synchronized(lock) { migrating = false }
            EventBus.notifyListChanged()
        }
    }

    // ---------- чтение ----------

    /** Новые сверху. */
    fun list(category: Category? = null): List<SandboxItem> = synchronized(lock) {
        items.filter { category == null || it.category == category }.reversed()
    }

    fun find(id: String): SandboxItem? = synchronized(lock) { items.firstOrNull { it.id == id } }

    fun fileFor(item: SandboxItem): File =
        File(File(root, item.category.dirName), "${item.id}_${item.name}")

    fun thumbFile(id: String): File = File(thumbsDir, "$id.jpg")

    fun counts(): Map<String, Int> = synchronized(lock) {
        Category.entries.associate { c -> Category.apiName(c) to items.count { it.category == c } }
    }

    fun usedBytes(): Long = synchronized(lock) { items.sumOf { it.sizeBytes } }

    fun freeSpaceMb(): Long = root.usableSpace / (1024 * 1024)

    // ---------- запись ----------

    /** Временный файл для потоковой загрузки (в той же ФС, что и песочница → rename без копирования). */
    fun newIncomingFile(): File = File(incomingDir, UUID.randomUUID().toString())

    /**
     * Потоково пишет [input] в песочницу. [length] < 0 — до конца потока.
     * Бросает [IllegalStateException], если поток оборвался раньше времени.
     */
    fun addStream(input: InputStream, length: Long, originalName: String, mime: String?, forced: Category?, folder: String? = null): SandboxItem {
        val tmp = newIncomingFile()
        try {
            tmp.outputStream().buffered(256 * 1024).use { out ->
                val buf = ByteArray(256 * 1024)
                var remaining = if (length >= 0) length else Long.MAX_VALUE
                var got = 0L
                var lastEmit = 0L
                while (remaining > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (n < 0) break
                    out.write(buf, 0, n)
                    remaining -= n
                    got += n
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastEmit > 250) { lastEmit = now; EventBus.incoming.tryEmit(EventBus.Incoming(originalName, got, length)) }
                }
                if (length >= 0 && remaining > 0) throw java.io.EOFException("upload interrupted")
                EventBus.incoming.tryEmit(EventBus.Incoming(originalName, -1, length))
            }
            return addFile(tmp, originalName, mime, forced, folder)
        } catch (e: Exception) {
            EventBus.incoming.tryEmit(EventBus.Incoming(originalName, -2, length))
            throw e
        } finally {
            tmp.delete()
        }
    }

    /** Переносит загруженный временный файл в песочницу. */
    fun addFile(tempFile: File, originalName: String, mime: String?, forced: Category?, folder: String? = null): SandboxItem {
        val safeName = sanitizeFileName(originalName.ifBlank { "file" })
        val category = forced ?: Category.forMime(mime)
            ?: throw UnsupportedTypeException(safeName)
        val id = newId()
        val dest = File(File(root, category.dirName), "${id}_$safeName")
        // rename — мгновенно; копия — если временный файл на другой ФС
        if (!tempFile.renameTo(dest)) {
            tempFile.copyTo(dest, overwrite = true)
            tempFile.delete()
        }
        val now = System.currentTimeMillis()
        var item = SandboxItem(
            id = id, category = category, name = safeName, folder = folder, sizeBytes = dest.length(),
            mime = mime, addedAt = iso(now), addedAtMs = now
        )
        // Метаданные и превью — до публикации в списке, чтобы карточка сразу была «нормальной».
        item = Previews.enrich(appContext, item, dest, thumbFile(id))
        synchronized(lock) {
            items.add(item)
            saveIndex()
        }
        EventBus.notifyListChanged()
        EventBus.notifyItemAdded(item)
        return item
    }

    fun addLink(url: String, name: String?): SandboxItem {
        val now = System.currentTimeMillis()
        val host = try { java.net.URI(url).host?.removePrefix("www.") } catch (e: Exception) { null }
        val item = SandboxItem(
            id = newId(), category = Category.LINKS,
            name = name?.takeIf { it.isNotBlank() } ?: url.removePrefix("http://").removePrefix("https://").take(80),
            title = name?.takeIf { it.isNotBlank() },
            subtitle = host,
            addedAt = iso(now), addedAtMs = now, url = url
        )
        synchronized(lock) {
            items.add(item)
            saveIndex()
        }
        EventBus.notifyListChanged()
        EventBus.notifyItemAdded(item)
        // Заголовок страницы и og:image подтягиваем в фоне — ссылка не должна ждать сеть.
        worker.execute {
            val enriched = Previews.enrichLink(item, thumbFile(item.id))
            if (enriched != item) update(enriched)
        }
        return item
    }

    private fun update(newItem: SandboxItem) {
        synchronized(lock) {
            val i = items.indexOfFirst { it.id == newItem.id }
            if (i < 0) return
            items[i] = newItem
            saveIndex()
        }
        EventBus.notifyListChanged()
    }

    fun delete(id: String): Boolean {
        val removed = synchronized(lock) {
            val i = items.indexOfFirst { it.id == id }
            if (i < 0) return false
            val item = items.removeAt(i)
            saveIndex()
            item
        }
        removeFiles(removed)
        EventBus.notifyListChanged()
        return true
    }

    fun clearCategory(category: Category?): Int {
        val removed = synchronized(lock) {
            val r = items.filter { category == null || it.category == category }
            items.removeAll(r.toSet())
            saveIndex()
            r
        }
        removed.forEach { removeFiles(it) }
        if (category == null) subsDir.listFiles()?.forEach { it.delete() }
        EventBus.notifyListChanged()
        return removed.size
    }

    // ---------- субтитры ----------
    // Файлы .srt/.vtt/.ass не показываются отдельной карточкой: они «прикрепляются» к видео
    // с тем же именем (movie.mkv ← movie.srt, movie.ru.srt) и подхватываются плеером.

    fun isSubtitle(name: String) = name.substringAfterLast('.', "").lowercase() in SUB_EXT

    fun addSubtitle(input: InputStream, length: Long, name: String): List<SandboxItem> {
        val safe = sanitizeFileName(name)
        val dest = File(subsDir, safe)
        dest.outputStream().use { out ->
            if (length >= 0) {
                val buf = ByteArray(64 * 1024); var left = length
                while (left > 0) { val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n < 0) break; out.write(buf, 0, n); left -= n }
            } else input.copyTo(out)
        }
        EventBus.notifyListChanged()
        return list(Category.VIDEOS).filter { subtitlesFor(it).any { f -> f.name == dest.name } }
    }

    fun subtitlesFor(video: SandboxItem): List<File> {
        val base = video.name.substringBeforeLast('.').lowercase()
        return subsDir.listFiles()?.filter { f ->
            val n = f.name.lowercase().substringBeforeLast('.')
            isSubtitle(f.name) && (n == base || n.startsWith("$base."))
        }?.sortedBy { it.name } ?: emptyList()
    }

    // ---------- внутреннее ----------

    private fun removeFiles(item: SandboxItem) {
        if (item.url == null) fileFor(item).delete()
        thumbFile(item.id).delete()
    }

    private fun loadIndex() {
        val arr = try {
            if (indexFile.exists()) JSONArray(indexFile.readText(Charsets.UTF_8)) else JSONArray()
        } catch (e: Exception) {
            // повреждённый индекс сохраняем для разбора, начинаем с чистого
            indexFile.renameTo(File(root, "index.broken.json"))
            JSONArray()
        }
        val loaded = ArrayList<SandboxItem>()
        for (i in 0 until arr.length()) {
            try {
                val it = SandboxItem.fromJson(arr.getJSONObject(i))
                // элементы, чьи файлы исчезли, отбрасываем
                if (it.url != null || fileFor(it).exists()) {
                    loaded.add(it.copy(hasThumb = it.hasThumb && thumbFile(it.id).exists()))
                }
            } catch (e: Exception) { /* битая запись — пропускаем */ }
        }
        // старые записи v1.0 без addedAtMs: порядок в файле = порядок добавления
        items.addAll(loaded)
        if (loaded.size != arr.length()) saveIndex()
    }

    /** Вызывать под [lock]. Атомарная запись: tmp → rename. */
    private fun saveIndex() {
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        root.mkdirs()
        val tmp = File(root, "index.json.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(indexFile)) {
            indexFile.writeText(arr.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun newId(): String = synchronized(lock) {
        var id: String
        do { id = UUID.randomUUID().toString().replace("-", "").substring(0, 10) } while (items.any { it.id == id })
        id
    }

    private fun sanitizeFileName(name: String): String {
        val cleaned = name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim().trimStart('.')
        val base = cleaned.ifBlank { "file" }
        if (base.length <= 120) return base
        val ext = base.substringAfterLast('.', "").take(10)
        return if (ext.isNotEmpty()) base.take(119 - ext.length) + "." + ext else base.take(120)
    }

    private fun iso(ms: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        fmt.timeZone = TimeZone.getDefault()
        return fmt.format(Date(ms))
    }

    private val SUB_EXT = setOf("srt", "vtt", "ass", "ssa")

    class UnsupportedTypeException(name: String) : Exception("unsupported file type: $name")

    companion object {
        @Volatile private var instance: SandboxStore? = null
        fun get(context: Context): SandboxStore =
            instance ?: synchronized(this) { instance ?: SandboxStore(context).also { instance = it } }
    }
}
