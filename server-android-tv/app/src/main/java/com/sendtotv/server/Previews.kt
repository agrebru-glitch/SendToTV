package com.sendtotv.server

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Генерация превью и метаданных:
 *  - фото: уменьшенная копия с учётом EXIF-поворота;
 *  - видео: «непустой» кадр из ~10 % длительности, разрешение, длительность;
 *  - аудио: обложка из тегов, название/исполнитель, длительность;
 *  - APK: иконка, название приложения, версия, пакет;
 *  - ссылки: og:image / заголовок страницы (в фоне).
 */
object Previews {

    private const val THUMB_MAX = 720
    private const val CARD_W = 640
    private const val CARD_H = 360

    fun enrich(context: Context, item: SandboxItem, file: File, thumb: File): SandboxItem = try {
        when (item.category) {
            Category.PHOTOS -> photo(item, file, thumb)
            Category.VIDEOS -> video(item, file, thumb)
            Category.AUDIO -> audio(item, file, thumb)
            Category.APPS -> apk(context, item, file, thumb)
            Category.DOCS -> Documents.preview(item, file, thumb)
            Category.LINKS -> item
        }
    } catch (t: Throwable) {
        item  // превью не критично; OOM на огромном фото тоже не должен ронять загрузку
    }

    // ---------- фото ----------

    private fun photo(item: SandboxItem, file: File, thumb: File): SandboxItem {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0) return item
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, THUMB_MAX) }
        var bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return item
        val rotation = try { ExifInterface(file.absolutePath).rotationDegrees } catch (e: Exception) { 0 }
        if (rotation != 0) bmp = rotate(bmp, rotation)
        bmp = scaleDown(bmp, THUMB_MAX)
        save(bmp, thumb)
        val (w, h) = if (rotation == 90 || rotation == 270) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
        return item.copy(width = w, height = h, subtitle = "$w×$h", hasThumb = true)
    }

    // ---------- видео ----------

    private fun video(item: SandboxItem, file: File, thumb: File): SandboxItem {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(file.absolutePath)
            val duration = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            var w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }

            // Первый кадр часто чёрный (заставка/затемнение) — пробуем несколько позиций.
            var best: Bitmap? = null
            for (fraction in doubleArrayOf(0.1, 0.25, 0.5, 0.0)) {
                val tUs = (duration * fraction * 1000).toLong()
                val frame = grabFrame(mmr, tUs, w, h) ?: continue
                if (!isMostlyDark(frame) || fraction == 0.0) { best?.recycle(); best = frame; break }
                if (best == null) best = frame else frame.recycle()
            }
            var hasThumb = false
            best?.let { save(scaleDown(it, THUMB_MAX), thumb); hasThumb = true }

            val parts = ArrayList<String>()
            if (w > 0 && h > 0) parts.add(resolutionLabel(w, h))
            if (duration > 0) parts.add(formatDuration(duration))
            return item.copy(
                width = w, height = h, durationMs = duration, hasThumb = hasThumb,
                subtitle = parts.joinToString(" • ").ifEmpty { null }
            )
        } finally {
            try { mmr.release() } catch (e: Exception) { }
        }
    }

    private fun grabFrame(mmr: MediaMetadataRetriever, tUs: Long, w: Int, h: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 27 && w > 0 && h > 0) {
            val scale = minOf(1f, THUMB_MAX.toFloat() / maxOf(w, h))
            mmr.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()))
        } else {
            mmr.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }
    } catch (e: Exception) { null }

    private fun isMostlyDark(bmp: Bitmap): Boolean {
        var sum = 0L; var n = 0
        val stepX = maxOf(1, bmp.width / 16); val stepY = maxOf(1, bmp.height / 9)
        var y = stepY / 2
        while (y < bmp.height) {
            var x = stepX / 2
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                sum += (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
                n++; x += stepX
            }
            y += stepY
        }
        return n > 0 && sum / n < 18
    }

    private fun resolutionLabel(w: Int, h: Int): String {
        val p = minOf(w, h)
        val tag = when {
            p >= 2100 -> "4K"
            p >= 1400 -> "1440p"
            p >= 1000 -> "1080p"
            p >= 700 -> "720p"
            else -> "${p}p"
        }
        return tag
    }

    // ---------- аудио ----------

    private fun audio(item: SandboxItem, file: File, thumb: File): SandboxItem {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(file.absolutePath)
            val title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()
            val artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()
            val album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()
            val duration = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            var hasThumb = false
            mmr.embeddedPicture?.let { bytes ->
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                opts.inSampleSize = sampleSize(opts.outWidth, opts.outHeight, 512)
                opts.inJustDecodeBounds = false
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts.apply { inJustDecodeBounds = false })?.let { cover ->
                    save(composeCentered(cover, averageColor(cover), 0.86f, rounded = 10f), thumb)
                    hasThumb = true
                }
            }
            val parts = listOfNotNull(artist?.takeIf { it.isNotEmpty() }, album?.takeIf { it.isNotEmpty() }).toMutableList()
            if (duration > 0) parts.add(formatDuration(duration))
            return item.copy(
                title = title?.takeIf { it.isNotEmpty() },
                subtitle = parts.joinToString(" • ").ifEmpty { null },
                durationMs = duration, hasThumb = hasThumb
            )
        } finally {
            try { mmr.release() } catch (e: Exception) { }
        }
    }

    // ---------- APK ----------

    private fun apk(context: Context, item: SandboxItem, file: File, thumb: File): SandboxItem {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val info = pm.getPackageArchiveInfo(file.absolutePath, 0) ?: return item.copy(subtitle = "APK • не удалось прочитать")
        val ai = info.applicationInfo ?: return item.copy(packageName = info.packageName)
        // без этого loadLabel/loadIcon не найдут ресурсы внутри архива
        ai.sourceDir = file.absolutePath
        ai.publicSourceDir = file.absolutePath
        val label = try { ai.loadLabel(pm).toString() } catch (e: Exception) { null }
        var hasThumb = false
        try {
            val icon = drawableToBitmap(ai.loadIcon(pm), 256)
            save(composeCentered(icon, averageColor(icon), 0.55f, rounded = 0f), thumb)
            hasThumb = true
        } catch (e: Exception) { }
        val version = info.versionName?.let { "v$it" }
        return item.copy(
            title = label?.takeIf { it.isNotBlank() && it != info.packageName },
            subtitle = listOfNotNull(version, info.packageName).joinToString(" • "),
            packageName = info.packageName,
            hasThumb = hasThumb
        )
    }

    // ---------- ссылки (сеть, вызывать в фоне) ----------

    fun enrichLink(item: SandboxItem, thumb: File): SandboxItem {
        val url = item.url ?: return item
        return try {
            val (html, finalUrl) = fetchHtml(url) ?: return item
            val ogTitle = meta(html, "og:title") ?: meta(html, "twitter:title")
            val pageTitle = ogTitle ?: Regex("<title[^>]*>([^<]{1,300})</title>", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)
            val imageUrl = meta(html, "og:image") ?: meta(html, "og:image:url") ?: meta(html, "twitter:image")
            var hasThumb = false
            if (imageUrl != null) {
                fetchBitmap(resolve(finalUrl, decodeEntities(imageUrl)), CARD_W)?.let { save(it, thumb); hasThumb = true }
            }
            if (!hasThumb) {
                // запасной вариант — иконка сайта на фоне её цвета
                val iconHref = Regex("<link[^>]+rel=[\"'](?:apple-touch-icon|icon|shortcut icon)[\"'][^>]*>", RegexOption.IGNORE_CASE)
                    .find(html)?.value?.let { Regex("href=[\"']([^\"']+)[\"']").find(it)?.groupValues?.get(1) }
                val candidates = listOfNotNull(iconHref?.let { resolve(finalUrl, decodeEntities(it)) },
                    resolve(finalUrl, "/apple-touch-icon.png"))
                for (c in candidates) {
                    val icon = fetchBitmap(c, 256) ?: continue
                    if (icon.width < 32) continue
                    save(composeCentered(icon, averageColor(icon), 0.45f, rounded = 18f), thumb)
                    hasThumb = true
                    break
                }
            }
            item.copy(
                title = item.title ?: pageTitle?.let { decodeEntities(it).trim().replace(Regex("\\s+"), " ") }?.take(140),
                hasThumb = hasThumb || item.hasThumb
            )
        } catch (e: Throwable) {
            item
        }
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 8000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36")
        c.setRequestProperty("Accept-Language", "ru,en;q=0.8")
        return c
    }

    private fun fetchHtml(url: String): Pair<String, String>? {
        val c = open(url)
        try {
            if (c.responseCode !in 200..299) return null
            val type = c.contentType ?: ""
            if (!type.contains("html", ignoreCase = true)) return null
            val bytes = c.inputStream.use { readLimited(it, 768 * 1024) }
            val charset = Regex("charset=([\\w-]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)
                ?: Regex("<meta[^>]+charset=[\"']?([\\w-]+)", RegexOption.IGNORE_CASE)
                    .find(String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1))?.groupValues?.get(1)
                ?: "UTF-8"
            val text = try { String(bytes, charset(charset)) } catch (e: Exception) { String(bytes, Charsets.UTF_8) }
            return text to c.url.toString()
        } finally { c.disconnect() }
    }

    private fun fetchBitmap(url: String, maxSide: Int): Bitmap? {
        val c = open(url)
        try {
            if (c.responseCode !in 200..299) return null
            val bytes = c.inputStream.use { readLimited(it, 8 * 1024 * 1024) }
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth <= 0) return null
            opts.inSampleSize = sampleSize(opts.outWidth, opts.outHeight, maxSide)
            opts.inJustDecodeBounds = false
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
            return scaleDown(bmp, maxSide)
        } finally { c.disconnect() }
    }

    private fun readLimited(input: java.io.InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun meta(html: String, key: String): String? {
        val k = Regex.escape(key)
        val a = Regex("<meta[^>]+(?:property|name)=[\"']$k[\"'][^>]+content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
        val b = Regex("<meta[^>]+content=[\"']([^\"']+)[\"'][^>]+(?:property|name)=[\"']$k[\"']", RegexOption.IGNORE_CASE)
        return (a.find(html) ?: b.find(html))?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun resolve(base: String, href: String): String = try { URL(URL(base), href).toString() } catch (e: Exception) { href }

    private fun decodeEntities(s: String): String = s
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }

    // ---------- bitmap helpers ----------

    internal fun sampleSize(w: Int, h: Int, target: Int): Int {
        var s = 1
        while (maxOf(w, h) / (s * 2) >= target) s *= 2
        return s
    }

    internal fun scaleDown(bmp: Bitmap, maxSide: Int): Bitmap {
        val m = maxOf(bmp.width, bmp.height)
        if (m <= maxSide) return bmp
        val k = maxSide.toFloat() / m
        val out = Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * k).toInt()), maxOf(1, (bmp.height * k).toInt()), true)
        if (out !== bmp) bmp.recycle()
        return out
    }

    private fun rotate(bmp: Bitmap, deg: Int): Bitmap {
        val m = Matrix().apply { postRotate(deg.toFloat()) }
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (out !== bmp) bmp.recycle()
        return out
    }

    private fun drawableToBitmap(d: Drawable, size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, size, size)
        d.draw(c)
        return bmp
    }

    internal fun averageColor(bmp: Bitmap): Int {
        var r = 0L; var g = 0L; var b = 0L; var n = 0L
        val step = maxOf(1, maxOf(bmp.width, bmp.height) / 24)
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                if (Color.alpha(c) > 200) { r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++ }
                x += step
            }
            y += step
        }
        if (n == 0L) return Color.rgb(40, 46, 58)
        // приглушаем, чтобы на фоне хорошо читалась иконка и белый текст
        val hsv = FloatArray(3)
        Color.colorToHSV(Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt()), hsv)
        hsv[1] = minOf(hsv[1], 0.6f)
        hsv[2] = hsv[2].coerceIn(0.22f, 0.42f)
        return Color.HSVToColor(hsv)
    }

    /** Картинка по центру карточки 16:9 на градиентном фоне. */
    internal fun composeCentered(src: Bitmap, bg: Int, heightFraction: Float, rounded: Float): Bitmap {
        val out = Bitmap.createBitmap(CARD_W, CARD_H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val hsv = FloatArray(3).also { Color.colorToHSV(bg, it) }
        val darker = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1], hsv[2] * 0.55f))
        c.drawRect(0f, 0f, CARD_W.toFloat(), CARD_H.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, CARD_W.toFloat(), CARD_H.toFloat(), bg, darker, Shader.TileMode.CLAMP)
        })
        val h = CARD_H * heightFraction
        val w = h * src.width / src.height.coerceAtLeast(1)
        val dst = RectF((CARD_W - w) / 2, (CARD_H - h) / 2, (CARD_W + w) / 2, (CARD_H + h) / 2)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (rounded > 0f) {
            c.drawRoundRect(RectF(dst.left, dst.top + 6, dst.right, dst.bottom + 6), rounded, rounded,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 })
            val shaderPaint = Paint(paint).apply {
                shader = android.graphics.BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(Matrix().apply {
                        setScale(dst.width() / src.width, dst.height() / src.height); postTranslate(dst.left, dst.top)
                    })
                }
            }
            c.drawRoundRect(dst, rounded, rounded, shaderPaint)
        } else {
            c.drawBitmap(src, null, dst, paint)
        }
        src.recycle()
        return out
    }

    internal fun save(bmp: Bitmap, out: File) {
        val tmp = File(out.parentFile, out.name + ".tmp")
        FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.JPEG, 86, it) }
        tmp.renameTo(out)
        bmp.recycle()
    }

    fun formatDuration(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(Locale.US, "%d:%02d", m, sec)
    }
}
