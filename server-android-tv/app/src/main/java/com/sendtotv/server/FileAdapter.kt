package com.sendtotv.server

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.sendtotv.server.databinding.ItemFileBinding
import com.sendtotv.server.databinding.ItemFolderBinding
import com.sendtotv.server.databinding.ItemSectionBinding

/** Строка сетки главного экрана: заголовок секции, «папка»-категория или файл. */
sealed class Row {
    abstract val key: String
    data class Section(val title: String, override val key: String = "s:$title") : Row()
    data class Folder(val category: Category, val count: Int) : Row() { override val key = "f:${category.dirName}" }
    data class File(val item: SandboxItem, val installed: String?) : Row() { override val key = "i:${item.id}" }
}

/**
 * Сетка на 12 колонок (Android TV Design): папка занимает 2 колонки (6 в ряд),
 * карточка файла — 3 колонки (4 в ряд, ≈196dp по гайдлайну), заголовок — всю ширину.
 */
class FileAdapter(
    private val store: SandboxStore,
    private val onFolder: (Category) -> Unit,
    private val onOpen: (SandboxItem) -> Unit,
    private val onActions: (SandboxItem) -> Unit
) : ListAdapter<Row, RecyclerView.ViewHolder>(Diff) {

    init { setHasStableIds(true) }

    override fun getItemId(position: Int): Long = getItem(position).key.hashCode().toLong()

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is Row.Section -> 0
        is Row.Folder -> 1
        is Row.File -> 2
    }

    fun spanOf(position: Int): Int = when (getItem(position)) {
        is Row.Section -> 12
        is Row.Folder -> 2
        is Row.File -> 3
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return when (viewType) {
            0 -> SectionVH(ItemSectionBinding.inflate(inf, parent, false))
            1 -> FolderVH(ItemFolderBinding.inflate(inf, parent, false)).also { focusScale(it.b.folderRoot, null) }
            else -> FileVH(ItemFileBinding.inflate(inf, parent, false)).also { focusScale(it.b.cardRoot, it.b) }
        }
    }

    /** Фокус: увеличение 1.1× + белая обводка (как у карточек TV Material). */
    private fun focusScale(v: View, file: ItemFileBinding?) {
        v.setOnFocusChangeListener { view, focused ->
            Anim.focus(view, focused)
            file?.tvName?.setTextColor(Themes.color(view.context, if (focused) R.attr.stvText else R.attr.stvText2Strong))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is Row.Section -> (holder as SectionVH).b.tvSection.text = row.title
            is Row.Folder -> bindFolder((holder as FolderVH).b, row)
            is Row.File -> bindFile((holder as FileVH).b, row)
        }
    }

    private fun bindFolder(b: ItemFolderBinding, row: Row.Folder) {
        val ctx = b.root.context
        b.folderBox.background = Ui.gradient(ctx, row.category)
        b.folderIcon.setImageResource(Ui.icon(row.category))
        b.folderName.setText(row.category.titleRes)
        b.folderCount.text = ctx.getString(R.string.files_count, row.count)
        b.folderRoot.setOnClickListener { onFolder(row.category) }
    }

    private fun bindFile(b: ItemFileBinding, row: Row.File) {
        val item = row.item
        val ctx = b.root.context
        b.tvName.text = item.displayName
        b.tvMeta.text = Ui.meta(ctx, item, row.installed)
        b.thumbBox.background = Ui.gradient(ctx, item.category)
        b.ivPlaceholder.setImageResource(Ui.icon(item.category))
        b.ivKind.setImageResource(Ui.icon(item.category))

        val thumb = store.thumbFile(item.id)
        if (item.hasThumb && thumb.exists()) {
            b.ivThumb.visibility = View.VISIBLE
            // ключ кэша учитывает время изменения — превью ссылки дописывается позже
            b.ivThumb.load(thumb) {
                crossfade(Anim.on)
                memoryCacheKey("${item.id}:${thumb.lastModified()}")
            }
        } else {
            b.ivThumb.setImageDrawable(null)
            b.ivThumb.visibility = View.GONE
        }
        val badge = when {
            item.durationMs > 0 -> Previews.formatDuration(item.durationMs)
            item.category == Category.APPS && row.installed != null -> ctx.getString(R.string.installed_badge)
            else -> null
        }
        b.tvBadge.visibility = if (badge != null) View.VISIBLE else View.GONE
        b.tvBadge.text = badge
        b.cardRoot.setOnClickListener { onOpen(item) }
        b.cardRoot.setOnLongClickListener { onActions(item); true }
    }

    class SectionVH(val b: ItemSectionBinding) : RecyclerView.ViewHolder(b.root)
    class FolderVH(val b: ItemFolderBinding) : RecyclerView.ViewHolder(b.root)
    class FileVH(val b: ItemFileBinding) : RecyclerView.ViewHolder(b.root)

    private object Diff : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(a: Row, b: Row) = a.key == b.key
        override fun areContentsTheSame(a: Row, b: Row) = a == b
    }
}
