package com.sendtotv.server

import android.Manifest
import android.animation.ValueAnimator
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.dispose
import android.widget.ImageView
import com.sendtotv.server.browser.BrowserActivity
import com.sendtotv.server.databinding.ActivityMainBinding
import com.sendtotv.server.databinding.ItemNavBinding
import com.sendtotv.server.http.DiscoveryResponder
import com.sendtotv.server.http.ServerService
import com.sendtotv.server.install.ApkInstaller
import com.sendtotv.server.settings.SettingsActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Главный экран. Навигация по Android TV Design: свёрнутая панель-«рельс» слева,
 * раскрывается при фокусе; «Главная» = ряд папок-категорий + недавние файлы
 * (логика как у файловых менеджеров), категория = сетка файлов.
 */
class MainActivity : com.sendtotv.server.ThemedActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: SandboxStore
    private lateinit var adapter: FileAdapter

    /** null — «Главная». */
    private var currentCategory: Category? = null
    private val navViews = LinkedHashMap<Category?, ItemNavBinding>()
    private var drawerExpanded = false
    private var drawerAnim: ValueAnimator? = null
    private var pendingNav: Job? = null
    private var lastAddress: String? = null
    private var toastJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        enableAmbient(binding.root, listOf(binding.content, binding.rail))
        store = SandboxStore.get(this)

        adapter = FileAdapter(store,
            onFolder = { selectCategory(it, focusGrid = true) },
            onOpen = { Navigator.open(this, it, null, fromRemote = false) },
            onActions = { ItemActions.show(this, it) }
        )
        val lm = GridLayoutManager(this, 12)
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = adapter.spanOf(position)
        }
        binding.recycler.layoutManager = lm
        binding.recycler.adapter = adapter
        binding.recycler.itemAnimator = null  // без «прыжков» карточек при обновлении списка

        buildNav()
        binding.addressChip.setOnClickListener { ConnectDialog.show(this) }
        binding.connectHint.setOnClickListener {
            // подсказку скрываем навсегда; «Подключить» остаётся сверху и в меню
            Prefs.connectHintHidden = true
            binding.connectHint.visibility = View.GONE
            binding.addressChip.requestFocus()
        }
        binding.root.viewTreeObserver.addOnGlobalFocusChangeListener { _, newFocus ->
            setDrawerExpanded(newFocus != null && isInDrawer(newFocus))
        }

        askNotificationPermission()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { EventBus.listChanged.collect { refreshList() } }
                launch { EventBus.itemAdded.collect { showReceived(it) } }
                launch { EventBus.incoming.collect { showIncoming(it) } }
                launch { EventBus.sessionChanged.collect { refreshStatus() } }
                launch { delay(700); while (true) { refreshStatus(); delay(4000) } }
            }
        }

        selectCategory(null, focusGrid = false)
        // фокус ставим после того, как окно получит фокус: иначе слушатель не срабатывает
        // и панель остаётся свёрнутой (замечено на реальном ТВ)
        binding.root.post {
            navViews[null]?.root?.requestFocus()
            setDrawerExpanded(currentFocus?.let { isInDrawer(it) } == true)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshList()
        ApkInstaller.resumePending(this)
    }



    // ---------- навигация ----------

    private fun buildNav() {
        val inf = LayoutInflater.from(this)
        val entries: List<Category?> = listOf(null) + Category.entries
        for (c in entries) {
            val b = ItemNavBinding.inflate(inf, binding.navList, false)
            b.navIcon.setImageResource(if (c == null) R.drawable.ic_home else Ui.icon(c))
            b.navLabel.setText(c?.titleRes ?: R.string.nav_home)
            b.root.setOnClickListener { selectCategory(c, focusGrid = true) }
            b.root.setOnFocusChangeListener { _, has ->
                Anim.focus(b.navIcon, has, 1.15f, 0f)
                // По гайдлайну страница обновляется при переходе между пунктами — с задержкой,
                // чтобы быстрое пролистывание не перестраивало сетку на каждом шаге.
                if (has && c != currentCategory) {
                    pendingNav?.cancel()
                    pendingNav = lifecycleScope.launch { delay(280); selectCategory(c, focusGrid = false) }
                }
            }
            binding.navList.addView(b.root)
            navViews[c] = b
        }
        addExtra(R.drawable.ic_qr, R.string.nav_connect) { ConnectDialog.show(this) }
        addExtra(R.drawable.ic_globe, R.string.nav_browser) { startActivity(BrowserActivity.intent(this, null)) }
        addExtra(R.drawable.ic_settings, R.string.nav_settings) { startActivity(SettingsActivity.intent(this)) }
    }

    private fun addExtra(icon: Int, label: Int, action: () -> Unit) {
        val b = ItemNavBinding.inflate(layoutInflater, binding.navExtra, false)
        b.navIcon.setImageResource(icon)
        b.navLabel.setText(label)
        b.navCount.visibility = View.GONE
        b.root.setOnClickListener { action() }
        binding.navExtra.addView(b.root)
    }

    private fun isInDrawer(v: View): Boolean {
        var p: View? = v
        while (p != null) {
            if (p === binding.drawer) return true
            p = p.parent as? View
        }
        return false
    }

    private fun setDrawerExpanded(expand: Boolean) {
        if (expand == drawerExpanded) return
        drawerExpanded = expand
        val from = binding.drawer.width.takeIf { it > 0 } ?: resources.getDimensionPixelSize(R.dimen.rail_collapsed)
        val to = resources.getDimensionPixelSize(if (expand) R.dimen.rail_expanded else R.dimen.rail_collapsed)
        drawerAnim?.cancel()
        drawerAnim = ValueAnimator.ofInt(from, to).apply {
            duration = Anim.d(180)
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                binding.drawer.layoutParams = binding.drawer.layoutParams.also { lp -> lp.width = it.animatedValue as Int }
            }
            start()
        }
        binding.tvLogo.animate().alpha(if (expand) 1f else 0f).setDuration(Anim.d(180)).start()
        setNavLabels(expand)
        // приглушаем контент под раскрытой панелью (modal drawer + scrim)
        binding.content.animate().alpha(if (expand) 0.45f else 1f).setDuration(Anim.d(180)).start()
    }

    private fun setNavLabels(show: Boolean) {
        listOf(binding.navList, binding.navExtra).forEach { list ->
            for (i in 0 until list.childCount) {
                val item = list.getChildAt(i)
                listOf(item.findViewById<View>(R.id.navLabel), item.findViewById<View>(R.id.navCount)).forEach { v ->
                    if (v == null) return@forEach
                    if (show) { v.visibility = View.VISIBLE; v.alpha = 0f; v.animate().alpha(1f).setStartDelay(Anim.d(60)).setDuration(Anim.d(160)).start() }
                    else { v.animate().cancel(); v.visibility = View.GONE }
                }
            }
        }
    }

    private fun selectCategory(c: Category?, focusGrid: Boolean) {
        pendingNav?.cancel()
        currentCategory = c
        navViews.forEach { (k, v) -> v.root.isActivated = k == c }
        binding.tvSectionTitle.setText(c?.titleRes ?: R.string.nav_home)
        Anim.fadeIn(binding.tvSectionTitle, 220, 8f)
        binding.recycler.animate().cancel()
        binding.recycler.alpha = 1f
        refreshList()
        binding.recycler.scrollToPosition(0)
        Anim.cascade(binding.recycler)
        if (focusGrid) pendingFocusGrid = true
    }

    private fun focusGrid() {
        binding.recycler.post {
            val target = binding.recycler.layoutManager?.findViewByPosition(firstFocusablePosition())
            if (target != null) target.requestFocus() else binding.recycler.requestFocus()
        }
    }

    private fun firstFocusablePosition(): Int =
        adapter.currentList.indexOfFirst { it !is Row.Section }.coerceAtLeast(0)

    override fun routeKeyEvent(event: KeyEvent): Boolean {
        val focused = currentFocus
        // Остановку сервера планируем только после ухода последнего экрана.
        // выход — только если и нажатие, и отпускание «Назад» были в меню
        // (иначе «Назад» из контента переводил фокус в меню, а отпускание тут же закрывало приложение)
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
            backPressedInMenu = focused == null || isInDrawer(focused)
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && !backPressedInMenu) return true
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP &&
            (focused == null || isInDrawer(focused))) {
            // из меню: сначала на «Главную», и только с неё — выход
            if (currentCategory != null) { selectCategory(null, focusGrid = false); focusActiveNav(); return true }
            finish()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN &&
            (focused == null || isInDrawer(focused))) return true
        if (event.action == KeyEvent.ACTION_DOWN && focused != null && !isInDrawer(focused)) {
            when (event.keyCode) {
                // «Влево» из первой колонки и «Назад» из сетки — к активному пункту меню
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    val next = focused.focusSearch(View.FOCUS_LEFT)
                    if (next == null || isInDrawer(next)) { focusActiveNav(); return true }
                }
                KeyEvent.KEYCODE_BACK -> { if (event.repeatCount == 0) onBackFromContent(focused); return true }
                // Вверх/вниз по строкам сетки — сами: нижние ряды («Папки») ещё не отрисованы,
                // и стандартный поиск фокуса уводил в боковое меню
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP -> {
                    if (moveGridRow(focused, if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1)) return true
                }
                KeyEvent.KEYCODE_MENU -> {
                    (binding.recycler.findContainingViewHolder(focused))?.let { vh ->
                        (adapter.currentList.getOrNull(vh.bindingAdapterPosition) as? Row.File)?.let {
                            ItemActions.show(this, it.item); return true
                        }
                    }
                }
            }
        }
        return super.routeKeyEvent(event)
    }

    /** Переход на соседнюю строку сетки с прокруткой; false — строки нет (отдаём системе). */
    private fun moveGridRow(focused: View, dir: Int): Boolean {
        val vh = binding.recycler.findContainingViewHolder(focused) ?: return false
        val pos = vh.bindingAdapterPosition
        if (pos == RecyclerView.NO_POSITION) return false
        val lm = binding.recycler.layoutManager as GridLayoutManager
        val lookup = lm.spanSizeLookup
        val rows = adapter.currentList
        val row = lookup.getSpanGroupIndex(pos, 12)
        val col = lookup.getSpanIndex(pos, 12) + adapter.spanOf(pos) / 2f
        // ближайшая строка в нужную сторону, где есть фокусируемые элементы (не заголовки)
        var p = pos + dir
        var targetRow = -1
        while (p in rows.indices) {
            if (rows[p] !is Row.Section) { val r = lookup.getSpanGroupIndex(p, 12); if (r != row) { targetRow = r; break } }
            p += dir
        }
        if (targetRow < 0) return dir < 0 && false
        // в этой строке — элемент, ближайший по колонке
        var best = -1; var bestD = Float.MAX_VALUE
        var q = p
        while (q in rows.indices && lookup.getSpanGroupIndex(q, 12) == targetRow) {
            if (rows[q] !is Row.Section) {
                val c = lookup.getSpanIndex(q, 12) + adapter.spanOf(q) / 2f
                val d = kotlin.math.abs(c - col)
                if (d < bestD) { bestD = d; best = q }
            }
            q += dir
        }
        if (best < 0) return false
        val target = best
        val v = lm.findViewByPosition(target)
        if (v != null && v.isShown && v.top >= 0 && v.bottom <= binding.recycler.height) { v.requestFocus(); return true }
        binding.recycler.smoothScrollToPosition(target)
        binding.recycler.postDelayed({ lm.findViewByPosition(target)?.requestFocus() ?: run {
            binding.recycler.scrollToPosition(target)
            binding.recycler.post { lm.findViewByPosition(target)?.requestFocus() }
        } }, if (Anim.on) 260 else 16)
        return true
    }

    /**
     * «Назад» из контента, как принято на ТВ:
     * папка → «Главная» (фокус на плитке этой папки); «Главная» → к первой карточке; оттуда → меню.
     */
    private var backPressedInMenu = false
    private var pendingFocusGrid = false

    private fun onBackFromContent(focused: View) {
        val c = currentCategory
        if (c != null) {
            selectCategory(null, focusGrid = false)
            binding.recycler.post {
                val i = adapter.currentList.indexOfFirst { it is Row.Folder && it.category == c }
                if (i >= 0) {
                    binding.recycler.scrollToPosition(i)
                    binding.recycler.post { (binding.recycler.layoutManager?.findViewByPosition(i) ?: binding.recycler).requestFocus() }
                } else focusGrid()
            }
            return
        }
        val pos = binding.recycler.findContainingViewHolder(focused)?.bindingAdapterPosition ?: -1
        if (pos > firstFocusablePosition()) {
            binding.recycler.smoothScrollToPosition(0)
            binding.recycler.postDelayed({ focusGrid() }, if (Anim.on) 250 else 16)
        } else focusActiveNav()
    }

    /** Фокус в меню: «Назад» отсюда закрыл бы приложение. */
    fun isMenuFocused(): Boolean = currentFocus?.let { isInDrawer(it) } ?: true

    private fun focusActiveNav() { navViews[currentCategory]?.root?.requestFocus() }

    // ---------- данные ----------

    private fun refreshStatus() {
        val ip = DiscoveryResponder.localIpAddress()
        val running = ServerService.isRunning
        val address = if (ip != null && ServerService.isRunning) "http://$ip:${ServerService.HTTP_PORT}" else null
        binding.tvAddress.text = when {
            ip == null -> getString(R.string.server_stopped)
            !running && ServerService.lastError != null -> getString(R.string.server_error, ServerService.lastError)
            else -> {
                // кто сейчас управляет ТВ
                val h = com.sendtotv.server.http.SessionManager.current()
                if (h != null) getString(R.string.connected_device, h.name) else "$ip:${ServerService.HTTP_PORT}"
            }
        }
        val ok = ip != null && running
        binding.statusDot.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (ok) R.color.success else R.color.warning))
        binding.tvConnectHint.text = if (address != null) getString(R.string.connect_hint_line, address.removePrefix("http://"))
            else getString(R.string.connect_hint_offline)
        if (address != lastAddress) {
            lastAddress = address
            binding.tvEmptyAddress.text = address ?: getString(R.string.server_stopped)
            binding.ivQrBig.setImageBitmap(address?.let { Ui.qr(it, 512) })
        }
    }

    private fun refreshList() {
        val all = store.list()
        val counts = Category.entries.associateWith { c -> all.count { it.category == c } }
        navViews.forEach { (c, v) ->
            val n = if (c == null) all.size else counts[c] ?: 0
            v.navCount.text = if (n > 0) n.toString() else ""
        }
        val rows = ArrayList<Row>()
        val c = currentCategory
        if (c == null) {
            if (all.isNotEmpty()) {
                rows.add(Row.Section(getString(R.string.section_recent)))
                all.take(8).forEach { rows.add(Row.File(it, installed(it))) }
                rows.add(Row.Section(getString(R.string.section_folders)))
                Category.entries.forEach { rows.add(Row.Folder(it, counts[it] ?: 0)) }
            }
        } else {
            val groups = all.filter { it.category == c }.groupBy { it.folder }
            groups.forEach { (folder, files) ->
                if (groups.size > 1 || folder != null) rows.add(Row.Section(folder ?: getString(R.string.loose_files), "folder:" + (folder ?: "")))
                (if (folder != null) files.asReversed() else files).forEach { rows.add(Row.File(it, installed(it))) }
            }
        }
        val hadGridFocus = currentFocus?.let { !isInDrawer(it) } == true
        adapter.submitList(rows) {
            if (pendingFocusGrid) { pendingFocusGrid = false; binding.recycler.post { focusGrid() } }
            else if (hadGridFocus && (currentFocus == null || !currentFocus!!.isShown) && rows.isNotEmpty()) focusGrid()
        }
        val count = if (c == null) all.size else counts[c] ?: 0
        binding.tvSectionMeta.text = getString(R.string.header_count, count, Ui.freeSpaceLabel(store.freeSpaceMb()))
        binding.emptyState.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        // на «Главной» с файлами — короткая подсказка (в пустом состоянии всё объяснено крупно)
        binding.connectHint.visibility =
            if (c == null && rows.isNotEmpty() && !Prefs.connectHintHidden) View.VISIBLE else View.GONE
    }

    private fun installed(item: SandboxItem): String? =
        if (item.category == Category.APPS) ApkInstaller.installedVersion(this, item.packageName) else null

    private fun showSymbol(icon: Int, background: android.graphics.drawable.Drawable?) {
        binding.toastThumb.apply {
            dispose()
            scaleType = ImageView.ScaleType.FIT_CENTER
            val inset = (11 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
            this.background = background
            setImageResource(icon)
        }
    }

    private var dismissing = false
    private fun scheduleToast(timeout: Long) {
        val toast = binding.toast
        toastJob?.cancel()
        if (dismissing || toast.visibility != View.VISIBLE) {
            dismissing = false
            Anim.fadeIn(toast, 220, 40f)
        }
        toastJob = lifecycleScope.launch {
            delay(timeout)
            dismissing = true
            Anim.fadeOut(toast, 220, 40f)
        }
    }

    private fun showReceived(item: SandboxItem) {
        if (!IdleScreen.active) idleScreen?.reset()
        if (Prefs.autoOpen && item.folder == null && item.category != Category.AUDIO && item.category != Category.APPS) {
            toastJob?.cancel()
            binding.toast.animate().cancel()
            binding.toast.visibility = View.GONE
            return
        }
        binding.toastText.text = item.displayName
        val thumb = store.thumbFile(item.id)
        if (item.hasThumb && thumb.exists()) binding.toastThumb.apply {
            background = null
            setPadding(0, 0, 0, 0)
            scaleType = ImageView.ScaleType.CENTER_CROP
            load(thumb)
        } else showSymbol(Ui.icon(item.category), Ui.gradient(this, item.category))
        binding.toastLabel.setText(R.string.received)
        binding.toastProgress.visibility = View.GONE
        scheduleToast(4000)
    }

    private fun showIncoming(inc: EventBus.Incoming) {
        if (!IdleScreen.active) idleScreen?.reset()
        if (inc.received == -2L) {
            if (binding.toastText.text == inc.name) {
                binding.toastLabel.setText(R.string.transfer_failed)
                binding.toastProgress.visibility = View.GONE
                scheduleToast(3500)
            }
            return
        }
        if (binding.toastProgress.visibility != View.VISIBLE || binding.toast.visibility != View.VISIBLE || dismissing) {
            showSymbol(R.drawable.ic_install, ContextCompat.getDrawable(this, R.drawable.bg_chip))
        }
        binding.toastText.text = inc.name
        binding.toastProgress.visibility = View.VISIBLE
        if (inc.received < 0 || inc.total <= 0) {
            binding.toastLabel.text = getString(R.string.transfer_preview)
            binding.toastProgress.isIndeterminate = true
        } else {
            val pct = (inc.received * 100 / inc.total).toInt().coerceIn(0, 100)
            binding.toastLabel.text = getString(R.string.transfer_progress, pct)
            binding.toastProgress.isIndeterminate = false
            binding.toastProgress.setProgressCompat(pct, Anim.on)
        }
        scheduleToast(15000)
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }
}

/** Диалог действий над элементом (долгое нажатие OK или кнопка «Меню»). */
object ItemActions {
    fun show(activity: AppCompatActivity, item: SandboxItem) {
        val store = SandboxStore.get(activity)
        val view = com.sendtotv.server.databinding.DialogActionsBinding.inflate(activity.layoutInflater)
        val dialog = AlertDialog.Builder(activity, R.style.Theme_SendToTV_Dialog).setView(view.root).create()
        view.dlgTitle.text = item.displayName
        val installed = if (item.category == Category.APPS) ApkInstaller.installedVersion(activity, item.packageName) else null
        view.dlgSubtitle.text = listOfNotNull(item.localizedSubtitle, item.url,
            if (item.url == null) Ui.humanSize(item.sizeBytes) else null,
            installed?.let { "${activity.getString(R.string.installed_badge)}: v$it" }).distinct().joinToString("\n")
        val thumb = store.thumbFile(item.id)
        view.dlgThumb.background = Ui.gradient(activity, item.category)
        if (item.hasThumb && thumb.exists()) view.dlgThumb.load(thumb) else view.dlgThumb.setImageResource(Ui.icon(item.category))

        fun add(icon: Int, label: Int, action: () -> Unit) {
            val row = com.sendtotv.server.databinding.ItemActionBinding.inflate(activity.layoutInflater, view.dlgActions, false)
            row.actIcon.setImageResource(icon)
            row.actLabel.setText(label)
            row.root.setOnClickListener { dialog.dismiss(); action() }
            view.dlgActions.addView(row.root)
        }
        when (item.category) {
            Category.VIDEOS, Category.AUDIO -> {
                add(R.drawable.ic_play, R.string.action_play) { Navigator.open(activity, item, "exo", false) }
                if (Navigator.isVlcInstalled(activity)) add(R.drawable.ic_vlc, R.string.action_play_vlc) { Navigator.openInVlc(activity, item) }
            }
            Category.APPS -> {
                add(R.drawable.ic_install, R.string.action_install) { ApkInstaller.install(activity, item) }
                ApkInstaller.launchIntent(activity, item.packageName)?.let { launch ->
                    add(R.drawable.ic_open_in, R.string.action_launch) {
                        try { activity.startActivity(launch) } catch (e: Exception) { }
                    }
                }
            }
            Category.LINKS -> add(R.drawable.ic_globe, R.string.action_open_browser) { Navigator.open(activity, item, null, false) }
            else -> add(R.drawable.ic_open_in, R.string.action_open) { Navigator.open(activity, item, null, false) }
        }
        add(R.drawable.ic_delete, if (item.url != null) R.string.action_delete_link else R.string.action_delete) {
            TvDialog.confirm(activity, activity.getString(R.string.delete_title, item.displayName), null,
                activity.getString(R.string.delete_confirm), danger = true) {
                store.delete(item.id)
                Toast.makeText(activity, R.string.deleted, Toast.LENGTH_SHORT).show()
            }
        }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        view.dlgActions.getChildAt(0)?.requestFocus()
    }
}

/** Диалог «Подключить»: большой QR и адрес. */
object ConnectDialog {
    fun show(activity: AppCompatActivity) {
        val ip = DiscoveryResponder.localIpAddress()
        val address = if (ip != null && ServerService.isRunning) "http://$ip:${ServerService.HTTP_PORT}" else null
        val v = com.sendtotv.server.databinding.DialogConnectBinding.inflate(activity.layoutInflater)
        v.connectAddress.text = address ?: activity.getString(R.string.server_stopped)
        v.connectQr.setImageBitmap(address?.let { Ui.qr(it, 512) })
        v.connectName.text = Prefs.deviceName
        val d = AlertDialog.Builder(activity, R.style.Theme_SendToTV_Dialog).setView(v.root).create()
        v.connectClose.setOnClickListener { d.dismiss() }
        d.show()
        d.window?.setBackgroundDrawableResource(android.R.color.transparent)
        v.connectClose.requestFocus()
    }
}

@Suppress("unused")
private fun ViewGroup.forEachChild(f: (View) -> Unit) { for (i in 0 until childCount) f(getChildAt(i)) }
