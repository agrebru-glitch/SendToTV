package com.sendtotv.server

import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import androidx.appcompat.app.AppCompatActivity

/**
 * Темы оформления ТВ-приложения.
 *  - «Графит» — тёмно-серая с синим акцентом;
 *  - «Полночь» — глубокий синий с голубым акцентом;
 *  - «Чёрная» (по умолчанию) — глубокий чёрный (для OLED) с выбираемым акцентом: его оттенками
 *    подкрашены панели, карточки, обводки и подсветка фона.
 * Цвета в разметке берутся из атрибутов темы (?attr/stv…), см. values/themes.xml.
 */
object Themes {

    data class Option(val id: String, val titleRes: Int)
    data class Accent(val id: String, val titleRes: Int, val color: Int)

    val themes = listOf(
        Option("graphite", R.string.theme_graphite),
        Option("midnight", R.string.theme_midnight),
        Option("black", R.string.theme_black)
    )

    val accents = listOf(
        Accent("Blue", R.string.accent_blue, 0xFF6F95EE.toInt()),
        Accent("Violet", R.string.accent_violet, 0xFFA58BEA.toInt()),
        Accent("Green", R.string.accent_green, 0xFF5CC48E.toInt()),
        Accent("Orange", R.string.accent_orange, 0xFFE8A06A.toInt()),
        Accent("Pink", R.string.accent_pink, 0xFFE58AB3.toInt()),
        Accent("Red", R.string.accent_red, 0xFFE07A80.toInt()),
        Accent("Teal", R.string.accent_teal, 0xFF5CC7BE.toInt()),
        Accent("Yellow", R.string.accent_yellow, 0xFFE3C26A.toInt())
    )

    fun key(): String = Prefs.theme + ":" + Prefs.accent + ":" + Prefs.animations + ":" + Prefs.languageCode

    fun styleRes(): Int = when (Prefs.theme) {
        "midnight" -> R.style.Theme_SendToTV_Midnight
        "black" -> when (Prefs.accent) {
            "Violet" -> R.style.Theme_SendToTV_Black_Violet
            "Green" -> R.style.Theme_SendToTV_Black_Green
            "Orange" -> R.style.Theme_SendToTV_Black_Orange
            "Pink" -> R.style.Theme_SendToTV_Black_Pink
            "Red" -> R.style.Theme_SendToTV_Black_Red
            "Teal" -> R.style.Theme_SendToTV_Black_Teal
            "Yellow" -> R.style.Theme_SendToTV_Black_Yellow
            else -> R.style.Theme_SendToTV_Black_Blue
        }
        else -> R.style.Theme_SendToTV
    }

    fun color(context: Context, attr: Int): Int {
        val tv = TypedValue()
        context.theme.resolveAttribute(attr, tv, true)
        return tv.data
    }
}

/** Базовая activity: применяет выбранную тему и пересоздаётся, если тему сменили в настройках. */
open class ThemedActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(Prefs.localized(newBase))
    }

    private var appliedTheme: String? = null
    protected var idleScreen: IdleScreen? = null
        private set

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        idleScreen?.reset()
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        idleScreen?.key(event) == true || routeKeyEvent(event)

    protected open fun routeKeyEvent(event: android.view.KeyEvent): Boolean = super.dispatchKeyEvent(event)

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean =
        idleScreen?.touch(event) == true || super.dispatchTouchEvent(event)

    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        if (event.isFromSource(android.view.InputDevice.SOURCE_CLASS_POINTER)) {
            val active = IdleScreen.active
            idleScreen?.reset()
            if (idleScreen != null && active) return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onPause() {
        idleScreen?.pause()
        super.onPause()
    }

    protected open val fullscreen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(Themes.styleRes())
        if (fullscreen) theme.applyStyle(R.style.ThemeOverlay_SendToTV_Fullscreen, true)
        if (!Prefs.animations) theme.applyStyle(R.style.ThemeOverlay_SendToTV_NoAnimations, true)
        appliedTheme = Themes.key()
        super.onCreate(savedInstanceState)
        // Android TV honors this only while our window is visible. The service never holds it.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onResume() {
        super.onResume()
        idleScreen?.resume()
        if (appliedTheme != Themes.key()) smoothRecreate()
    }

    /**
     * Пересоздать экран с новой темой без вспышки: снимок старого экрана кладётся поверх
     * нового и плавно растворяется (кросс-фейд между темами).
     */
    fun smoothRecreate() {
        try {
            val root = window.decorView
            if (root.width > 0 && root.height > 0) {
                val bmp = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
                root.draw(android.graphics.Canvas(bmp))
                snapshot = bmp
            }
        } catch (e: Throwable) { snapshot = null }
        recreate()
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        val bmp = snapshot ?: return
        snapshot = null
        val decor = window.decorView as android.view.ViewGroup
        val iv = android.widget.ImageView(this).apply {
            setImageBitmap(bmp); scaleType = android.widget.ImageView.ScaleType.FIT_XY; elevation = 100f
        }
        decor.addView(iv, android.view.ViewGroup.LayoutParams(-1, -1))
        iv.animate().alpha(0f).setStartDelay(60).setDuration(if (Prefs.animations) 380 else 1)
            .withEndAction { decor.removeView(iv); bmp.recycle() }.start()
    }

    companion object { private var snapshot: android.graphics.Bitmap? = null }

    // ----- защита от выгорания: плывущий фон + микросдвиг -----
    private var ambient: AmbientDrawable? = null
    private var shift: PixelShift? = null

    fun enableAmbientPublic(root: android.view.View, shiftViews: List<android.view.View>) = enableAmbient(root, shiftViews)

    protected fun enableAmbient(root: android.view.View, shiftViews: List<android.view.View>) {
        ambient = AmbientDrawable(this).also { root.background = it }
        shift = PixelShift(shiftViews)
        idleScreen = IdleScreen(this) { running ->
            if (running) {
                ambient?.start()
                shift?.start()
            } else {
                ambient?.stop()
                shift?.stop()
            }
        }
    }

    override fun onStart() { super.onStart(); ambient?.start(); shift?.start() }
    override fun onStop() { ambient?.stop(); shift?.stop(); super.onStop() }
}
