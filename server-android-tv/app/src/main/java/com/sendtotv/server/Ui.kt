package com.sendtotv.server

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.Locale

/** Общие UI-хелперы: иконки и цвета категорий, размеры, QR. */
object Ui {

    fun icon(c: Category?): Int = when (c) {
        null -> R.drawable.ic_all
        Category.PHOTOS -> R.drawable.ic_photo
        Category.VIDEOS -> R.drawable.ic_video
        Category.AUDIO -> R.drawable.ic_audio
        Category.DOCS -> R.drawable.ic_doc
        Category.APPS -> R.drawable.ic_apps
        Category.LINKS -> R.drawable.ic_link
    }

    fun gradient(context: Context, c: Category): GradientDrawable {
        val (a, b) = when (c) {
            Category.PHOTOS -> R.color.cat_photos_a to R.color.cat_photos_b
            Category.VIDEOS -> R.color.cat_videos_a to R.color.cat_videos_b
            Category.AUDIO -> R.color.cat_audio_a to R.color.cat_audio_b
            Category.DOCS -> R.color.cat_docs_a to R.color.cat_docs_b
            Category.APPS -> R.color.cat_apps_a to R.color.cat_apps_b
            Category.LINKS -> R.color.cat_links_a to R.color.cat_links_b
        }
        // Приглушаем: меньше насыщенности, глубже тон — цвет категории узнаваем, но не «кричит»
        // и не выжигает экран; поверх — лёгкий блик сверху для объёма.
        return GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(mute(ContextCompat.getColor(context, a), 0.50f, 0.42f), mute(ContextCompat.getColor(context, b), 0.45f, 0.26f))
        ).apply { gradientType = GradientDrawable.LINEAR_GRADIENT }
    }

    private fun mute(color: Int, sat: Float, value: Float): Int {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color, hsv)
        hsv[1] = hsv[1] * sat
        hsv[2] = value
        return android.graphics.Color.HSVToColor(hsv)
    }

    private val locale get() = Locale.forLanguageTag(Prefs.languageCode)
    private fun unit(ru: String, en: String) = if (Prefs.languageCode == "ru") ru else en
    fun humanSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes " + unit("Б", "B")
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(locale, "%.0f " + unit("КБ", "KB"), kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(locale, "%.1f " + unit("МБ", "MB"), mb)
        return String.format(locale, "%.2f " + unit("ГБ", "GB"), mb / 1024.0)
    }

    fun freeSpaceLabel(mb: Long): String =
        if (mb >= 1024) String.format(locale, "%.1f " + unit("ГБ", "GB"), mb / 1024.0) else "$mb " + unit("МБ", "MB")

    /** Короткая строка под названием карточки. */
    fun meta(context: Context, item: SandboxItem, installedVersion: String?): String {
        val parts = ArrayList<String>()
        when (item.category) {
            Category.LINKS -> item.subtitle?.let { parts.add(it) } ?: item.url?.let { parts.add(it) }
            Category.APPS -> {
                if (installedVersion != null) parts.add(context.getString(R.string.installed_badge))
                item.subtitle?.substringBefore(" • ")?.let { if (it.startsWith("v")) parts.add(it) }
                parts.add(humanSize(item.sizeBytes))
            }
            Category.VIDEOS -> {
                if (item.width > 0) parts.add(item.subtitle?.substringBefore(" • ") ?: "")
                parts.add(humanSize(item.sizeBytes))
            }
            Category.AUDIO -> {
                val artist = item.subtitle?.split(" • ")?.firstOrNull { !it.contains(":") }
                artist?.let { parts.add(it) }
                parts.add(humanSize(item.sizeBytes))
            }
            Category.DOCS -> {
                item.localizedSubtitle?.let { parts.add(it) }
                parts.add(humanSize(item.sizeBytes))
            }
            Category.PHOTOS -> {
                if (item.width > 0) parts.add("${item.width}×${item.height}")
                parts.add(humanSize(item.sizeBytes))
            }
        }
        return parts.filter { it.isNotBlank() }.joinToString(" • ")
    }

    fun qr(text: String, size: Int): Bitmap? = try {
        val hints = mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        val px = IntArray(m.width * m.height)
        for (y in 0 until m.height) for (x in 0 until m.width) {
            px[y * m.width + x] = if (m.get(x, y)) Color.BLACK else Color.WHITE
        }
        Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)
    } catch (e: Exception) { null }
}
