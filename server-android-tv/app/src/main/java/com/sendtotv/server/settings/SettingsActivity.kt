package com.sendtotv.server.settings

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.sendtotv.server.Anim
import com.sendtotv.server.BuildConfig
import com.sendtotv.server.Cleanup
import com.sendtotv.server.Loading
import com.sendtotv.server.Prefs
import com.sendtotv.server.R
import com.sendtotv.server.SandboxStore
import com.sendtotv.server.StorageLocations
import com.sendtotv.server.Themes
import com.sendtotv.server.TvDialog
import com.sendtotv.server.Ui
import com.sendtotv.server.browser.AdBlock
import com.sendtotv.server.databinding.ActivitySettingsBinding
import com.sendtotv.server.databinding.ItemActionBinding
import com.sendtotv.server.databinding.SaverDelayBinding
import com.sendtotv.server.databinding.ItemSettingBinding
import com.sendtotv.server.databinding.ViewLoadingBinding
import com.sendtotv.server.http.DiscoveryResponder
import com.sendtotv.server.http.ServerService

/**
 * Настройки — двухпанельный экран, как в Android TV: слева список, справа варианты
 * выбранного пункта (видно, из чего выбираешь). «Вправо»/OK — к вариантам, «Влево»/«Назад» — обратно.
 * Только понятные пользователю пункты.
 */
class SettingsActivity : com.sendtotv.server.ThemedActivity() {

    private lateinit var b: ActivitySettingsBinding

    /** Вариант справа. [swatch] — цветной кружок вместо радиокнопки (акцентные цвета). */
    private class Opt(val label: String, val selected: () -> Boolean, val swatch: Int? = null, val icon: Int? = null, val apply: () -> Unit)

    /** Пункт слева. [restart] — после выбора экран перекрашивается (тема, акцент, анимации). */
    private class Item(
        val icon: Int, val title: Int, val desc: String, val value: () -> String,
        val options: () -> List<Opt>, val restart: Boolean = false, val tint: (() -> Int?)? = null
    )

    private val items = ArrayList<Item>()
    private val rows = ArrayList<ItemSettingBinding>()
    private val optPainters = ArrayList<() -> Unit>()
    private var current = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        enableAmbient(b.root, listOf(b.leftCol, b.optionsPane))
        buildItems()
        buildRows()
        updateInfo()
        if (savedInstanceState == null) Anim.cascade(b.settingsList)
        val restore = (savedInstanceState?.getInt("focus", 0) ?: 0).coerceIn(0, rows.size - 1)
        showOptions(restore, animate = false)
        rows.getOrNull(restore)?.root?.requestFocus()
        if (savedInstanceState?.getBoolean("inOptions") == true) b.optList.post { focusOptions() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("focus", current.coerceAtLeast(0))
        outState.putBoolean("inOptions", b.optList.hasFocus())
    }

    // ---------- модель ----------

    private fun on(v: Boolean, yes: Int, no: Int) = getString(if (v) yes else no)

    private fun toggle(get: () -> Boolean, set: (Boolean) -> Unit, yes: Int, no: Int) = listOf(
        Opt(getString(yes), { get() }) { set(true) },
        Opt(getString(no), { !get() }) { set(false) }
    )

    private fun buildItems() {
        items.clear()
        val store = SandboxStore.get(this)
        items += Item(R.drawable.ic_badge, R.string.set_name, getString(R.string.set_name_hint), { Prefs.deviceName }, {
            listOf(Opt(getString(R.string.set_name_change), { false }, icon = R.drawable.ic_badge) { editName() })
        })
        val languages = listOf("" to getString(R.string.language_system), "ru" to "Русский", "en" to "English")
        items += Item(R.drawable.ic_globe, R.string.set_language, getString(R.string.language_desc),
            { languages.firstOrNull { it.first == Prefs.language }?.second ?: languages.first().second },
            { languages.map { (id, label) -> Opt(label, { Prefs.language == id }) { Prefs.language = id } } },
            restart = true)
        items += Item(R.drawable.ic_palette, R.string.set_theme, getString(R.string.set_theme_desc),
            { getString(Themes.themes.first { it.id == Prefs.theme }.titleRes) }, {
                Themes.themes.map { t -> Opt(getString(t.titleRes), { Prefs.theme == t.id }) { Prefs.theme = t.id } }
            }, restart = true)
        if (Prefs.theme == "black") {
            items += Item(R.drawable.ic_dot_big, R.string.set_accent, getString(R.string.set_accent_desc),
                { getString(Themes.accents.first { it.id == Prefs.accent }.titleRes) }, {
                    Themes.accents.map { a -> Opt(getString(a.titleRes), { Prefs.accent == a.id }, swatch = a.color) { Prefs.accent = a.id } }
                }, restart = true, tint = { Themes.accents.firstOrNull { it.id == Prefs.accent }?.color })
        }
        items += Item(R.drawable.ic_speed, R.string.set_animations, getString(R.string.set_animations_desc),
            { on(Prefs.animations, R.string.set_animations_on, R.string.set_animations_off) },
            { toggle({ Prefs.animations }, { Prefs.animations = it }, R.string.set_animations_on, R.string.set_animations_off) }, restart = true)
        val savers = listOf("clock" to R.string.saver_clock, "dvd" to R.string.saver_dvd,
            "time" to R.string.saver_time, "off" to R.string.saver_off)
        items += Item(R.drawable.ic_stat_tv, R.string.saver, getString(R.string.saver_desc),
            { getString(savers.firstOrNull { it.first == Prefs.saver }?.second ?: R.string.saver_clock) },
            { savers.map { (id, label) ->
                Opt(getString(label), { Prefs.saver == id }) {
                    Prefs.saver = id
                    idleScreen?.reset()
                    if (id != "off") b.root.post { idleScreen?.show() }
                }
            } })
        items += Item(R.drawable.ic_timer, R.string.saver_delay, getString(R.string.saver_delay_desc),
            { getString(R.string.saver_minutes, Prefs.idleMinutes) },
            { emptyList() })
        items += Item(R.drawable.ic_play, R.string.set_autoopen, getString(R.string.set_autoopen_desc),
            { on(Prefs.autoOpen, R.string.set_autoopen_on, R.string.set_autoopen_off) },
            { toggle({ Prefs.autoOpen }, { Prefs.autoOpen = it }, R.string.set_autoopen_on, R.string.set_autoopen_off) })
        val players = listOf("ask" to R.string.set_player_ask, "builtin" to R.string.set_player_builtin, "vlc" to R.string.set_player_vlc)
        items += Item(R.drawable.ic_video, R.string.set_player, getString(R.string.set_player_desc),
            { getString(players.firstOrNull { it.first == Prefs.player }?.second ?: R.string.set_player_ask) },
            { players.map { (id, t) -> Opt(getString(t), { Prefs.player == id }) { Prefs.player = id } } })
        items += Item(R.drawable.ic_desktop, R.string.set_desktop, getString(R.string.set_desktop_desc),
            { on(Prefs.desktopMode, R.string.set_desktop_on, R.string.set_desktop_off) },
            { toggle({ Prefs.desktopMode }, { Prefs.desktopMode = it }, R.string.set_desktop_on, R.string.set_desktop_off) })
        items += Item(R.drawable.ic_shield, R.string.set_adblock, getString(R.string.set_adblock_desc),
            { on(Prefs.adblock, R.string.set_adblock_on, R.string.set_adblock_off) }, {
                val at = Prefs.adblockUpdatedAt
                val whenText = if (at > 0) java.text.SimpleDateFormat("d MMMM yyyy", java.util.Locale.forLanguageTag(Prefs.languageCode)).format(java.util.Date(at))
                    else getString(R.string.adblock_builtin)
                toggle({ Prefs.adblock }, { Prefs.adblock = it; if (it) AdBlock.preload(this) }, R.string.set_adblock_on, R.string.set_adblock_off) +
                    Opt(getString(R.string.set_adblock_update) + " • " + getString(R.string.adblock_status, whenText), { false }, icon = R.drawable.ic_refresh) { updateAdblock() } +
                    Opt(getString(R.string.set_adblock_auto) + ": " + getString(if (Prefs.adblockAutoUpdate) R.string.set_adblock_auto_on else R.string.set_adblock_auto_off).lowercase(),
                        { Prefs.adblockAutoUpdate }, icon = R.drawable.ic_timer) { Prefs.adblockAutoUpdate = !Prefs.adblockAutoUpdate; showOptions(current, false); focusOptions() }
            })
        items += Item(R.drawable.ic_broom, R.string.set_clear_browser, getString(R.string.set_clear_browser_confirm),
            { getString(R.string.set_clear_browser_hint) }, {
                listOf(Opt(getString(R.string.clear), { false }, icon = R.drawable.ic_broom) {
                    AdBlock.clearBrowserData(this) { runOnUiThread { Toast.makeText(this, R.string.set_clear_browser_done, Toast.LENGTH_SHORT).show() } }
                })
            })
        val speeds = listOf(R.string.set_speed_slow, R.string.set_speed_normal, R.string.set_speed_fast)
        items += Item(R.drawable.ic_mouse, R.string.set_cursor, getString(R.string.set_cursor_desc),
            { getString(speeds[Prefs.cursorSpeed.coerceIn(0, 2)]) },
            { speeds.mapIndexed { i, t -> Opt(getString(t), { Prefs.cursorSpeed == i }) { Prefs.cursorSpeed = i } } })
        items += Item(R.drawable.ic_storage, R.string.set_storage, getString(R.string.set_storage_desc), {
            val cur = StorageLocations.current(this)
            (StorageLocations.list(this).firstOrNull { it.dir.canonicalPath == cur.canonicalPath }?.title ?: cur.absolutePath) +
                " • " + getString(R.string.storage_free, Ui.humanSize(cur.usableSpace))
        }, {
            val cur = StorageLocations.current(this)
            StorageLocations.list(this).map { l ->
                Opt(l.title + " — " + getString(R.string.storage_free, Ui.humanSize(l.freeBytes)), { l.dir.canonicalPath == cur.canonicalPath }) {
                    if (l.dir.canonicalPath == cur.canonicalPath) return@Opt
                    TvDialog.confirm(this, getString(R.string.storage_move_title),
                        getString(R.string.storage_move_text, store.list().size, Ui.humanSize(store.usedBytes()), l.title) +
                            (if (l.removable) "\n\n" + getString(R.string.storage_removable_note) else ""),
                        getString(R.string.storage_move)) { migrate(l.dir) }
                }
            }
        })
        val days = listOf(0, 1, 7, 30)
        items += Item(R.drawable.ic_timer, R.string.set_cleanup, getString(R.string.set_cleanup_desc),
            { if (Prefs.cleanupDays == 0) getString(R.string.set_cleanup_never) else getString(R.string.set_cleanup_days, Prefs.cleanupDays) },
            { days.map { d -> Opt(if (d == 0) getString(R.string.set_cleanup_never) else getString(R.string.set_cleanup_days, d), { Prefs.cleanupDays == d }) {
                Prefs.cleanupDays = d; Cleanup.run(this) } } })
        items += Item(R.drawable.ic_wifi, R.string.set_background, getString(R.string.set_background_desc),
            { on(Prefs.runInBackground, R.string.set_background_on, R.string.set_background_off) },
            { toggle({ Prefs.runInBackground }, { Prefs.runInBackground = it }, R.string.set_background_on, R.string.set_background_off) })
        items += Item(R.drawable.ic_delete, R.string.set_clear, getString(R.string.set_clear_confirm),
            { getString(R.string.set_clear_hint, Ui.humanSize(store.usedBytes())) }, {
                listOf(Opt(getString(R.string.delete_confirm), { false }, icon = R.drawable.ic_delete) {
                    TvDialog.confirm(this, getString(R.string.set_clear), getString(R.string.set_clear_confirm),
                        getString(R.string.delete_confirm), danger = true) {
                        store.clearCategory(null)
                        Toast.makeText(this, R.string.set_clear_done, Toast.LENGTH_SHORT).show()
                        refreshValues(); updateInfo()
                    }
                })
            })
    }

    // ---------- левая колонка ----------

    private fun buildRows() {
        b.settingsList.removeAllViews(); rows.clear()
        items.forEachIndexed { i, it ->
            val r = ItemSettingBinding.inflate(layoutInflater, b.settingsList, false)
            r.setIcon.setImageResource(it.icon)
            it.tint?.invoke()?.let { c -> r.setIcon.imageTintList = ColorStateList.valueOf(c) }
            r.setTitle.setText(it.title)
            r.setValue.text = it.value()
            r.root.setOnFocusChangeListener { v, has ->
                Anim.focus(v, has, 1.02f, 6f)
                if (has && current != i) showOptions(i, animate = true)
            }
            r.root.setOnClickListener { focusOptions() }
            r.root.setOnKeyListener { _, code, e ->
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT && e.action == KeyEvent.ACTION_DOWN) { focusOptions(); true } else false
            }
            b.settingsList.addView(r.root); rows += r
        }
    }

    private fun refreshValues() {
        items.forEachIndexed { i, it ->
            val tv = rows.getOrNull(i)?.setValue ?: return@forEachIndexed
            val v = it.value()
            if (tv.text.toString() != v) {
                tv.text = v
                tv.translationY = 10f; tv.alpha = 0f
                tv.animate().translationY(0f).alpha(1f).setDuration(Anim.d(220)).start()
            }
        }
    }

    // ---------- правая панель ----------

    private var renderedIndex = -1
    private fun showOptions(index: Int, animate: Boolean) {
        val it = items.getOrNull(index) ?: return
        current = index
        b.optionsPane.animate().cancel()
        val fill = {
            renderedIndex = index
            b.optIcon.setImageResource(it.icon)
            b.optTitle.setText(it.title)
            b.optDesc.text = it.desc
            renderOptions(it)
        }
        if (animate && Anim.on) {
            b.optionsPane.animate().alpha(0.15f).translationX(12f).setDuration(80).withEndAction {
                fill()
                b.optionsPane.animate().alpha(1f).translationX(0f).setDuration(180).start()
            }.start()
        } else {
            b.optionsPane.alpha = 1f
            b.optionsPane.translationX = 0f
            fill()
        }
    }

    private fun renderOptions(item: Item) {
        b.optList.removeAllViews()
        optPainters.clear()
        if (item.title == R.string.saver_delay) {
            renderDelay()
            return
        }
        item.options().forEach { o ->
            val r = ItemActionBinding.inflate(layoutInflater, b.optList, false)
            if (item.title == R.string.saver) {
                val params = r.root.layoutParams as android.view.ViewGroup.MarginLayoutParams
                params.height = (46 * resources.displayMetrics.density).toInt()
                params.topMargin = (5 * resources.displayMetrics.density).toInt()
            }
            r.actLabel.text = o.label
            val paint = {
                val sel = o.selected()
                when {
                    o.swatch != null -> {
                        r.actIcon.setImageResource(if (sel) R.drawable.ic_radio_on else R.drawable.ic_dot_big)
                        r.actIcon.imageTintList = ColorStateList.valueOf(o.swatch)
                    }
                    o.icon != null -> r.actIcon.setImageResource(o.icon)
                    else -> r.actIcon.setImageResource(if (sel) R.drawable.ic_radio_on else R.drawable.ic_radio_off)
                }
                r.root.isActivated = sel
            }
            paint()
            optPainters += paint
            r.root.setOnFocusChangeListener { v, has -> Anim.focus(v, has, 1.02f, 4f) }
            r.root.setOnClickListener {
                o.apply()
                if (item.restart) { smoothRecreate(); return@setOnClickListener }
                refreshValues(); updateInfo()
                optPainters.forEach { p -> p() }  // перерисовываем отметки, не теряя фокус
            }
            r.root.setOnKeyListener { _, code, e ->
                if ((code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_BACK) && e.action == KeyEvent.ACTION_DOWN) {
                    rows.getOrNull(current)?.root?.requestFocus(); true
                } else false
            }
            b.optList.addView(r.root)
        }
    }

    private fun renderDelay() {
        val row = SaverDelayBinding.inflate(layoutInflater, b.optList, false)
        val bar = row.minutes
        fun display(value: Int) {
            val text = getString(R.string.saver_minutes, value)
            row.value.text = text
            bar.contentDescription = text
        }
        bar.progress = Prefs.idleMinutes
        display(bar.progress)
        bar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(view: android.widget.SeekBar, progress: Int, fromUser: Boolean) = display(progress)
            override fun onStartTrackingTouch(view: android.widget.SeekBar) {}
            override fun onStopTrackingTouch(view: android.widget.SeekBar) {
                Prefs.idleMinutes = view.progress
                refreshValues()
            }
        })
        row.root.setOnClickListener {
            Prefs.idleMinutes = bar.progress
            refreshValues()
            rows[current].root.requestFocus()
        }
        row.root.setOnKeyListener { _, code, event ->
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val step = if (event.repeatCount > 6) 3 else 1
                        bar.progress += if (code == KeyEvent.KEYCODE_DPAD_RIGHT) step else -step
                    }
                    true
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        bar.progress = Prefs.idleMinutes
                        rows[current].root.requestFocus()
                    }
                    true
                }
                else -> false
            }
        }
        b.optList.addView(row.root)
    }

    private fun focusOptions() {
        if (renderedIndex != current) showOptions(current, false)
        val n = b.optList.childCount
        if (n == 0) return
        val sel = (0 until n).firstOrNull { b.optList.getChildAt(it).isActivated } ?: 0
        b.optList.getChildAt(sel).requestFocus()
    }

    private fun updateInfo() {
        val store = SandboxStore.get(this)
        val ip = DiscoveryResponder.localIpAddress()
        b.tvSettingsInfo.text = getString(R.string.settings_info, BuildConfig.VERSION_NAME,
            if (ip != null) "http://$ip:${ServerService.HTTP_PORT}" else getString(R.string.server_stopped),
            Ui.humanSize(store.usedBytes()), Ui.freeSpaceLabel(store.freeSpaceMb()))
    }

    // ---------- действия ----------

    private fun loadingDialog(icon: Int, title: String, sub: String?): Pair<AlertDialog, ViewLoadingBinding> {
        val v = ViewLoadingBinding.inflate(layoutInflater)
        v.loading.setBackgroundResource(R.drawable.bg_panel)
        Loading.start(v, icon, title, sub)
        val dlg = AlertDialog.Builder(this, R.style.Theme_SendToTV_Dialog).setView(v.root).setCancelable(false).create()
        dlg.show()
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
        return dlg to v
    }

    private fun migrate(target: java.io.File) {
        val (dlg, v) = loadingDialog(R.drawable.ic_storage, getString(R.string.storage_moving), " ")
        val store = SandboxStore.get(this)
        Thread {
            val error = try {
                var last = 0L
                store.migrateTo(target) { done, total ->
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - last > 150 || done == total) {
                        last = now
                        runOnUiThread {
                            val pct = if (total > 0) (done * 100 / total).toInt() else 100
                            v.loadingSub.text = "$pct% • " + Ui.humanSize(done) + " " + getString(R.string.transfer_of) + " " + Ui.humanSize(total)
                        }
                    }
                }
                null
            } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            runOnUiThread {
                Loading.stop(v); dlg.dismiss()
                Toast.makeText(this, if (error == null) getString(R.string.storage_moved)
                    else getString(R.string.storage_move_failed, error), Toast.LENGTH_LONG).show()
                refreshValues(); updateInfo(); showOptions(current, animate = false)
            }
        }.start()
    }

    private fun updateAdblock() {
        val (dlg, v) = loadingDialog(R.drawable.ic_shield, getString(R.string.adblock_updating), getString(R.string.adblock_updating_hint))
        AdBlock.update(this) { ok, n ->
            runOnUiThread {
                Loading.stop(v); dlg.dismiss()
                Toast.makeText(this, if (ok) getString(R.string.adblock_updated, n / 1000) else getString(R.string.adblock_update_failed),
                    Toast.LENGTH_LONG).show()
                refreshValues(); showOptions(current, animate = false)
            }
        }
    }

    private fun editName() {
        TvDialog.input(this, getString(R.string.set_name), getString(R.string.set_name_hint), Prefs.deviceName) { v ->
            v.trim().takeIf { it.isNotEmpty() }?.let { Prefs.deviceName = it.take(40) }
            refreshValues()
        }
    }

    companion object {
        fun intent(context: Context) = Intent(context, SettingsActivity::class.java)
    }
}
