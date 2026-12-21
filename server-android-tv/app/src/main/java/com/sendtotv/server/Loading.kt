package com.sendtotv.server

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import com.sendtotv.server.databinding.ViewLoadingBinding

/**
 * Заглушка загрузки: иконка (документ, фото, APK) внутри вращающегося кольца,
 * мягко «дышащий» ореол и покачивание иконки. При выключенных анимациях —
 * статичная иконка с кольцом.
 */
object Loading {

    fun start(b: ViewLoadingBinding, iconRes: Int, text: String, sub: String? = null) {
        b.loadingIcon.setImageResource(iconRes)
        b.loadingText.text = text
        b.loadingSub.text = sub
        b.loadingSub.visibility = if (sub.isNullOrEmpty()) View.GONE else View.VISIBLE
        (b.root.getTag(R.id.loading) as? AnimatorSet)?.cancel()
        if (!Anim.on) {
            b.loadingSpinner.isIndeterminate = false
            b.loadingSpinner.progress = 30
            return
        }
        fun loop(target: View, prop: String, vararg values: Float, ms: Long) =
            ObjectAnimator.ofFloat(target, prop, *values).apply {
                duration = ms
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = AccelerateDecelerateInterpolator()
            }
        val set = AnimatorSet().apply {
            playTogether(
                loop(b.loadingHalo, "scaleX", 0.82f, 1.12f, ms = 1100),
                loop(b.loadingHalo, "scaleY", 0.82f, 1.12f, ms = 1100),
                loop(b.loadingHalo, "alpha", 0.55f, 1f, ms = 1100),
                loop(b.loadingIcon, "translationY", 4f, -6f, ms = 900),
                loop(b.loadingIcon, "rotation", -5f, 5f, ms = 1400)
            )
        }
        b.root.setTag(R.id.loading, set)
        set.start()
    }

    fun stop(b: ViewLoadingBinding) {
        (b.root.getTag(R.id.loading) as? AnimatorSet)?.cancel()
    }
}
