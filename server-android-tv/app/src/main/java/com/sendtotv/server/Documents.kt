package com.sendtotv.server

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile

/**
 * Превью и метаданные документов.
 *  - PDF: первая страница (PdfRenderer), число страниц;
 *  - DOCX/PPTX/XLSX: встроенная миниатюра docProps/thumbnail.jpeg или текст первой страницы;
 *  - ODT/ODS/ODP: Thumbnails/thumbnail.png (есть в каждом ODF-файле);
 *  - EPUB/FB2: обложка, название и автор;
 *  - TXT/MD/CSV/JSON/RTF/HTML: «страница» с первыми строками (UTF-8 или CP1251).
 */
object Documents {

    private const val W = 640
    private const val H = 360

    fun ext(name: String) = name.substringAfterLast('.', "").lowercase()

    fun preview(item: SandboxItem, file: File, thumb: File): SandboxItem {
        val e = ext(item.name)
        return when (e) {
            "pdf" -> pdf(item, file, thumb)
            "docx", "pptx", "xlsx" -> ooxml(item, file, thumb, e)
            "odt", "ods", "odp" -> odf(item, file, thumb, e)
            "epub" -> epub(item, file, thumb)
            "fb2" -> fb2(item, file, thumb)
            "doc", "xls", "ppt" -> { save(page(null, e), thumb); item.copy(hasThumb = true, subtitle = label(e)) }
            else -> {
                val text = readTextHead(file, 6000)
                val cleaned = when (e) {
                    "rtf" -> stripRtf(text)
                    "html", "htm", "xml" -> stripTags(text)
                    else -> text
                }
                save(page(cleaned, e), thumb)
                item.copy(hasThumb = true, subtitle = label(e))
            }
        }
    }

    fun label(e: String): String = when (e) {
        "doc", "docx", "odt", "rtf" -> "Текст"
        "xls", "xlsx", "ods", "csv", "tsv" -> "Таблица"
        "ppt", "pptx", "odp" -> "Презентация"
        "epub", "fb2" -> "Книга"
        "pdf" -> "PDF"
        "md", "markdown" -> "Markdown"
        else -> e.uppercase()
    }

    // ---------- форматы ----------

    private fun pdf(item: SandboxItem, file: File, thumb: File): SandboxItem {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                val pages = r.pageCount
                if (pages > 0) {
                    r.openPage(0).use { p ->
                        val scale = 600f / maxOf(p.width, p.height)
                        val bmp = Bitmap.createBitmap(maxOf(1, (p.width * scale).toInt()), maxOf(1, (p.height * scale).toInt()), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        save(onDesk(bmp, "pdf"), thumb)
                    }
                }
                return item.copy(hasThumb = pages > 0, subtitle = "PDF • ${pages} стр.")
            }
        }
    }

    private fun ooxml(item: SandboxItem, file: File, thumb: File, e: String): SandboxItem {
        ZipFile(file).use { z ->
            var subtitle = label(e)
            var text: String? = null
            when (e) {
                "docx" -> text = z.text("word/document.xml")?.let { xmlParagraphs(it, "</w:p>") }
                "pptx" -> {
                    val n = z.entries().asSequence().count { Regex("ppt/slides/slide\\d+\\.xml").matches(it.name) }
                    subtitle = "Презентация • $n слайд."
                    text = z.text("ppt/slides/slide1.xml")?.let { xmlParagraphs(it, "</a:p>") }
                }
                "xlsx" -> {
                    val n = z.entries().asSequence().count { Regex("xl/worksheets/sheet\\d+\\.xml").matches(it.name) }
                    subtitle = "Таблица • листов: $n"
                    text = z.text("xl/sharedStrings.xml")?.let { s ->
                        Regex("<t[^>]*>([^<]*)</t>").findAll(s).take(60).map { unescape(it.groupValues[1]) }.joinToString("   ")
                    }
                }
            }
            val title = z.text("docProps/core.xml")?.let { Regex("<dc:title>([^<]+)</dc:title>").find(it)?.groupValues?.get(1) }
            val embedded = z.bytes("docProps/thumbnail.jpeg") ?: z.bytes("docProps/thumbnail.png")
            val bmp = embedded?.let { decode(it) }
            save(if (bmp != null) onDesk(bmp, e) else page(text, e), thumb)
            return item.copy(hasThumb = true, subtitle = subtitle, title = title?.let { unescape(it).trim() }?.takeIf { it.length in 2..120 })
        }
    }

    private fun odf(item: SandboxItem, file: File, thumb: File, e: String): SandboxItem {
        ZipFile(file).use { z ->
            val bmp = z.bytes("Thumbnails/thumbnail.png")?.let { decode(it) }
            val text = if (bmp == null) z.text("content.xml")?.let { xmlParagraphs(it, "</text:p>") } else null
            save(if (bmp != null) onDesk(bmp, e) else page(text, e), thumb)
            return item.copy(hasThumb = true, subtitle = label(e))
        }
    }

    private fun epub(item: SandboxItem, file: File, thumb: File): SandboxItem {
        ZipFile(file).use { z ->
            val container = z.text("META-INF/container.xml")
            val opfPath = container?.let { Regex("full-path=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            val opf = opfPath?.let { z.text(it) }
            val base = opfPath?.substringBeforeLast('/', "")?.let { if (it.isEmpty()) "" else "$it/" } ?: ""
            val title = opf?.let { Regex("<dc:title[^>]*>([^<]+)</dc:title>").find(it)?.groupValues?.get(1) }
            val author = opf?.let { Regex("<dc:creator[^>]*>([^<]+)</dc:creator>").find(it)?.groupValues?.get(1) }
            // обложка: <meta name="cover" content="id"> → item href; или properties="cover-image"; или файл с "cover" в имени
            var coverHref: String? = null
            if (opf != null) {
                val coverId = Regex("<meta[^>]+name=\"cover\"[^>]+content=\"([^\"]+)\"").find(opf)?.groupValues?.get(1)
                    ?: Regex("<meta[^>]+content=\"([^\"]+)\"[^>]+name=\"cover\"").find(opf)?.groupValues?.get(1)
                val items = Regex("<item\\s[^>]*>").findAll(opf).map { it.value }.toList()
                val tag = items.firstOrNull { it.contains("cover-image") }
                    ?: coverId?.let { id -> items.firstOrNull { it.contains("id=\"$id\"") } }
                coverHref = tag?.let { Regex("href=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            }
            val coverEntry = coverHref?.let { base + java.net.URLDecoder.decode(it, "UTF-8") }
                ?: z.entries().asSequence().map { it.name }
                    .firstOrNull { it.contains("cover", true) && Regex(".*\\.(jpe?g|png)$", RegexOption.IGNORE_CASE).matches(it) }
            val bmp = coverEntry?.let { z.bytes(it) }?.let { decode(it) }
            save(if (bmp != null) Previews.composeCentered(bmp, Previews.averageColor(bmp), 0.9f, 6f) else page(title, "epub"), thumb)
            return item.copy(
                hasThumb = true,
                title = title?.let { unescape(it).trim() },
                subtitle = listOfNotNull(author?.let { unescape(it).trim() }, "EPUB").joinToString(" • ")
            )
        }
    }

    private fun fb2(item: SandboxItem, file: File, thumb: File): SandboxItem {
        // FB2 бывает с картинками внутри (десятки МБ) — читаем ограниченно
        val text = readTextHead(file, 24 * 1024 * 1024)
        val info = Regex("<title-info>(.*?)</title-info>", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1) ?: ""
        val title = Regex("<book-title>([^<]+)</book-title>").find(info)?.groupValues?.get(1)
        val first = Regex("<first-name>([^<]+)</first-name>").find(info)?.groupValues?.get(1)
        val last = Regex("<last-name>([^<]+)</last-name>").find(info)?.groupValues?.get(1)
        val author = listOfNotNull(first, last).joinToString(" ").ifBlank { null }
        val coverId = Regex("<coverpage>.*?href=\"#([^\"]+)\"", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1)
        val bmp = coverId?.let { id ->
            Regex("<binary[^>]+id=\"${Regex.escape(id)}\"[^>]*>([^<]+)</binary>").find(text)?.groupValues?.get(1)
        }?.let { b64 -> try { decode(Base64.decode(b64.trim(), Base64.DEFAULT)) } catch (e: Exception) { null } }
        val body = if (bmp == null) Regex("<body[^>]*>(.*)", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1)?.let { stripTags(it.take(8000)) } else null
        save(if (bmp != null) Previews.composeCentered(bmp, Previews.averageColor(bmp), 0.9f, 6f) else page(body ?: title, "fb2"), thumb)
        return item.copy(
            hasThumb = true,
            title = title?.let { unescape(it).trim() },
            subtitle = listOfNotNull(author, "FB2").joinToString(" • ")
        )
    }

    // ---------- рисование ----------

    private fun accent(e: String): Int = when (e) {
        "pdf" -> 0xFFE5484D.toInt()
        "doc", "docx", "odt", "rtf" -> 0xFF2F6FEB.toInt()
        "xls", "xlsx", "ods", "csv", "tsv" -> 0xFF1F9D55.toInt()
        "ppt", "pptx", "odp" -> 0xFFE8710A.toInt()
        "epub", "fb2" -> 0xFF8B5CF6.toInt()
        else -> 0xFF64748B.toInt()
    }

    private fun desk(c: Canvas, e: String) {
        val a = accent(e)
        val hsv = FloatArray(3).also { Color.colorToHSV(a, it) }
        val top = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1] * 0.55f, 0.30f))
        val bottom = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1] * 0.6f, 0.16f))
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, W.toFloat(), H.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        })
    }

    private fun badge(c: Canvas, e: String, rightOf: Float, bottom: Float) {
        val text = e.uppercase().take(5)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 22f; typeface = Typeface.DEFAULT_BOLD }
        val w = p.measureText(text) + 24
        val r = RectF(rightOf - w / 2, bottom - 36, rightOf + w / 2, bottom)
        c.drawRoundRect(r, 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent(e) })
        c.drawText(text, r.left + 12, r.bottom - 10, p)
    }

    /** Миниатюра документа «лежит» на цветном фоне, как в файловых менеджерах. */
    private fun onDesk(src: Bitmap, e: String): Bitmap {
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        desk(c, e)
        val h = H * 0.86f
        val w = (h * src.width / src.height.coerceAtLeast(1)).coerceAtMost(W * 0.9f)
        val hh = w * src.height / src.width.coerceAtLeast(1)
        val dst = RectF((W - w) / 2, (H - hh) / 2, (W + w) / 2, (H + hh) / 2)
        c.drawRoundRect(RectF(dst.left, dst.top + 5, dst.right, dst.bottom + 5), 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 })
        c.drawBitmap(src, null, dst, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        badge(c, e, dst.right - 4, dst.bottom - 10)
        src.recycle()
        return out
    }

    /** «Страница» с первыми строками текста. */
    private fun page(text: String?, e: String): Bitmap {
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        desk(c, e)
        val pw = 230f; val ph = 316f
        val r = RectF((W - pw) / 2, (H - ph) / 2, (W + pw) / 2, (H + ph) / 2)
        c.drawRoundRect(RectF(r.left, r.top + 5, r.right, r.bottom + 5), 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 })
        c.drawRoundRect(r, 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        val body = text?.trim()?.replace(Regex("[ \\t]+"), " ")?.replace(Regex("\\n{3,}"), "\n\n")?.take(1500)
        if (!body.isNullOrEmpty()) {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A3F47.toInt(); textSize = 11f }
            @Suppress("DEPRECATION")
            val layout = StaticLayout(body, tp, (pw - 32).toInt(), Layout.Alignment.ALIGN_NORMAL, 1.15f, 0f, false)
            c.save()
            c.clipRect(r.left + 16, r.top + 16, r.right - 16, r.bottom - 16)
            c.translate(r.left + 16, r.top + 16)
            layout.draw(c)
            c.restore()
        } else {
            // пустая страница со «строками»
            val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE3E6EA.toInt() }
            var y = r.top + 28
            while (y < r.bottom - 30) { c.drawRoundRect(RectF(r.left + 18, y, r.right - 18 - (y % 40), y + 7), 3f, 3f, lp); y += 18 }
        }
        badge(c, e, r.right - 4, r.bottom - 10)
        return out
    }

    private fun save(bmp: Bitmap, thumb: File) = Previews.save(bmp, thumb)

    private fun decode(bytes: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) return null
        o.inSampleSize = Previews.sampleSize(o.outWidth, o.outHeight, 640)
        o.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    }

    // ---------- текст ----------

    private fun ZipFile.bytes(name: String): ByteArray? {
        val e = getEntry(name) ?: return null
        if (e.size > 16 * 1024 * 1024) return null
        return getInputStream(e).use { it.readBytes() }
    }

    private fun ZipFile.text(name: String): String? = bytes(name)?.toString(Charsets.UTF_8)

    private fun xmlParagraphs(xml: String, paraEnd: String): String =
        unescape(xml.replace(paraEnd, "\n").replace(Regex("<[^>]+>"), "")).trim()

    private fun stripTags(s: String) = unescape(
        s.replace(Regex("<(script|style)[^>]*>.*?</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), " ")
            .replace(Regex("</(p|div|br|h\\d|li|tr|section|title)>|<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]+>"), "")
    ).trim()

    private fun stripRtf(s: String) = s
        .replace(Regex("\\\\par[d]?"), "\n")
        .replace(Regex("\\{\\\\\\*[^{}]*\\}"), "")
        .replace(Regex("\\\\'([0-9a-fA-F]{2})")) { m -> String(byteArrayOf(m.groupValues[1].toInt(16).toByte()), Charset.forName("windows-1251")) }
        .replace(Regex("\\\\u(-?\\d+)\\??")) { m -> m.groupValues[1].toInt().let { (if (it < 0) it + 65536 else it).toChar().toString() } }
        .replace(Regex("\\\\[a-z]+-?\\d* ?"), "")
        .replace(Regex("[{}]"), "")
        .trim()

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&#39;", "'").replace("&nbsp;", " ").replace("&amp;", "&")

    /** Первые [limit] байт файла как текст: UTF-8 (с BOM/UTF-16), иначе CP1251 — частый случай для русских .txt. */
    fun readTextHead(file: File, limit: Int): String {
        val bytes = file.inputStream().use { input ->
            val buf = ByteArray(minOf(limit.toLong(), file.length()).toInt())
            var off = 0
            while (off < buf.size) { val n = input.read(buf, off, buf.size - off); if (n < 0) break; off += n }
            if (off < buf.size) buf.copyOf(off) else buf
        }
        return decodeText(bytes)
    }

    fun decodeText(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, Charsets.UTF_16LE).drop(1)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, Charsets.UTF_16BE).drop(1)
        // xml/fb2 может явно указывать кодировку
        val head = String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1)
        Regex("encoding=[\"']([\\w-]+)[\"']").find(head)?.groupValues?.get(1)?.let { enc ->
            try { return String(bytes, Charset.forName(enc)) } catch (e: Exception) { }
        }
        return try {
            // хвост мог обрезаться посреди многобайтного символа — отрезаем до 3 байт
            val dec = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            var end = bytes.size
            var result: String? = null
            for (cut in 0..3) {
                if (end - cut < 0) break
                try { result = dec.decode(ByteBuffer.wrap(bytes, 0, end - cut)).toString(); break } catch (e: CharacterCodingException) { }
            }
            result?.removePrefix("\uFEFF") ?: String(bytes, Charset.forName("windows-1251"))
        } catch (e: Exception) {
            String(bytes, Charset.forName("windows-1251"))
        }
    }
}
