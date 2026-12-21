package com.sendtotv.server

import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.view.animation.DecelerateInterpolator
import android.view.animation.LayoutAnimationController

/**
 * Анимации интерфейса. Включены по умолчанию; выключаются в настройках
 * («Анимации интерфейса») — тогда всё меняется мгновенно.
 */
object Anim {
    val on: Boolean get() = Prefs.animations

    /** Длительность с учётом настройки. */
    fun d(ms: Long): Long = if (on) ms else 0L

    fun fadeIn(v: View, ms: Long = 200, fromY: Float = 0f) {
        v.animate().cancel()
        if (!on) { v.alpha = 1f; v.translationY = 0f; v.visibility = View.VISIBLE; return }
        v.alpha = 0f; v.translationY = fromY; v.visibility = View.VISIBLE
        v.animate().alpha(1f).translationY(0f).setDuration(ms).setInterpolator(DecelerateInterpolator()).start()
    }

    fun fadeOut(v: View, ms: Long = 200, toY: Float = 0f) {
        v.animate().cancel()
        if (!on || v.visibility != View.VISIBLE) { v.visibility = View.GONE; return }
        v.animate().alpha(0f).translationY(toY).setDuration(ms).withEndAction { v.visibility = View.GONE }.start()
    }

    /** Фокус-«подъём» карточки (Android TV: увеличение ~1.1×). */
    fun focus(v: View, focused: Boolean, scale: Float = 1.1f, elevation: Float = 16f) {
        val s = if (focused) scale else 1f
        val z = if (focused) elevation else 0f
        if (!on) { v.scaleX = s; v.scaleY = s; v.translationZ = z; return }
        v.animate().scaleX(s).scaleY(s).translationZ(z).setDuration(150).setInterpolator(DecelerateInterpolator()).start()
    }

    /** Появление элементов сетки «волной» при смене раздела. */
    fun cascade(group: ViewGroup) {
        if (!on) { group.layoutAnimation = null; return }
        val a = AnimationUtils.loadAnimation(group.context, R.anim.item_enter)
        group.layoutAnimation = LayoutAnimationController(a, 0.06f)
        group.scheduleLayoutAnimation()
    }
}
