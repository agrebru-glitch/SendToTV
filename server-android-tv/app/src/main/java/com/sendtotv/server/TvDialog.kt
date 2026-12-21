package com.sendtotv.server

import android.app.Activity
import android.app.Dialog
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.appcompat.app.AlertDialog
import com.sendtotv.server.databinding.DialogTvBinding
import com.sendtotv.server.databinding.ItemActionBinding

/**
 * Единые диалоги для ТВ вместо системных AlertDialog: у системных на тёмной теме
 * выбранный пункт почти не виден. Здесь каждый пункт — плашка, которая в фокусе
 * становится белой, первый пункт получает фокус сразу.
 */
object TvDialog {

    class Option(val icon: Int, val label: String, val danger: Boolean = false, val action: () -> Unit)

    /** Флажок под списком (например, «Запомнить выбор»). */
    class Remember(val label: String, var checked: Boolean = false)

    fun show(
        activity: Activity,
        title: String,
        message: String? = null,
        options: List<Option>,
        remember: Remember? = null,
        cancelable: Boolean = true,
        focusIndex: Int = 0
    ): Dialog {
        val b = DialogTvBinding.inflate(activity.layoutInflater)
        val d = AlertDialog.Builder(activity, R.style.Theme_SendToTV_Dialog).setView(b.root).setCancelable(cancelable).create()
        b.dlgTitle.text = title
        if (!message.isNullOrEmpty()) { b.dlgMessage.text = message; b.dlgMessage.visibility = View.VISIBLE }
        val rows = ArrayList<View>()
        for (o in options) {
            val r = ItemActionBinding.inflate(activity.layoutInflater, b.dlgOptions, false)
            r.actIcon.setImageResource(o.icon)
            r.actLabel.text = o.label
            if (o.danger) r.actLabel.setTextColor(activity.getColorStateList(R.color.danger_content))
            if (o.danger) r.actIcon.imageTintList = activity.getColorStateList(R.color.danger_content)
            r.root.setOnClickListener { d.dismiss(); o.action() }
            b.dlgOptions.addView(r.root)
            rows.add(r.root)
        }
        if (remember != null) {
            val r = ItemActionBinding.inflate(activity.layoutInflater, b.dlgOptions, false)
            fun paint() {
                r.actIcon.setImageResource(if (remember.checked) R.drawable.ic_check_box else R.drawable.ic_check_box_empty)
                r.actLabel.text = remember.label
            }
            paint()
            (r.root.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.topMargin =
                (16 * activity.resources.displayMetrics.density).toInt()
            r.root.setOnClickListener { remember.checked = !remember.checked; paint() }
            b.dlgOptions.addView(r.root)
        }
        d.show()
        d.window?.setBackgroundDrawableResource(android.R.color.transparent)
        if (Anim.on) {
            b.dlgRoot.alpha = 0f; b.dlgRoot.scaleX = 0.94f; b.dlgRoot.scaleY = 0.94f
            b.dlgRoot.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start()
        }
        rows.getOrNull(focusIndex)?.requestFocus()
        return d
    }

    fun confirm(activity: Activity, title: String, message: String?, confirmLabel: String, danger: Boolean = false,
                onConfirm: () -> Unit): Dialog =
        show(activity, title, message, listOf(
            Option(if (danger) R.drawable.ic_delete else R.drawable.ic_check, confirmLabel, danger, onConfirm),
            Option(R.drawable.ic_close, activity.getString(R.string.cancel)) { }
        ), focusIndex = if (danger) 1 else 0)  // для опасных действий фокус по умолчанию на «Отмена»

    fun input(activity: Activity, title: String, message: String?, initial: String, onSave: (String) -> Unit): Dialog {
        lateinit var dlg: Dialog
        val b = DialogTvBinding.inflate(activity.layoutInflater)
        dlg = AlertDialog.Builder(activity, R.style.Theme_SendToTV_Dialog).setView(b.root).create()
        b.dlgTitle.text = title
        if (!message.isNullOrEmpty()) { b.dlgMessage.text = message; b.dlgMessage.visibility = View.VISIBLE }
        b.dlgInput.visibility = View.VISIBLE
        b.dlgInput.setText(initial)
        b.dlgInput.setSelection(initial.length)
        val save = { onSave(b.dlgInput.text.toString()); dlg.dismiss() }
        b.dlgInput.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { save(); true } else false }
        b.dlgInput.imeOptions = EditorInfo.IME_ACTION_DONE
        for ((icon, label, act) in listOf(
            Triple(R.drawable.ic_check, activity.getString(R.string.save), save),
            Triple(R.drawable.ic_close, activity.getString(R.string.cancel)) { dlg.dismiss() })) {
            val r = ItemActionBinding.inflate(activity.layoutInflater, b.dlgOptions, false)
            r.actIcon.setImageResource(icon); r.actLabel.text = label
            r.root.setOnClickListener { act() }
            b.dlgOptions.addView(r.root)
        }
        dlg.show()
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
        b.dlgInput.requestFocus()
        b.dlgInput.postDelayed({
            (activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(b.dlgInput, InputMethodManager.SHOW_IMPLICIT)
        }, 200)
        return dlg
    }
}
