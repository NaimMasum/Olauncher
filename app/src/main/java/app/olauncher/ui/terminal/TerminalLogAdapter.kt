package app.olauncher.ui.terminal

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import app.olauncher.data.AppModel
import app.olauncher.databinding.ItemTerminalLogBinding

class TerminalLogAdapter(
    private var theme: TerminalTheme,
    private val onAppClicked: (AppModel.App) -> Unit,
    private val onItemClicked: (CharSequence) -> Unit,
    private val onNotificationReplyRequested: ((Int) -> Unit)? = null,
    private val onActionCommand: ((String) -> Unit)? = null
) : RecyclerView.Adapter<TerminalLogAdapter.ViewHolder>() {

    companion object {
        private const val MAX_LOG_ITEMS = 600
    }

    private val items = ArrayList<TerminalLogItem>()
    private var cachedTypeface: android.graphics.Typeface? = null
    private var cachedFontResId: Int? = Int.MIN_VALUE
    private var currentFontId: String = "theme"
    private var currentFontSizeSp: Int = 13
    private var currentFontDarkness: Int = 0
    private var currentFontBold: Boolean = false
    private var currentFontShadow: Int = 0

    private fun getTypeface(context: android.content.Context): android.graphics.Typeface {
        if (cachedFontResId != theme.fontResId || cachedTypeface == null) {
            cachedFontResId = theme.fontResId
            cachedTypeface = theme.resolveTypeface(context, currentFontId)
        }
        return cachedTypeface!!
    }

    fun setFont(fontId: String, fontSizeSp: Int, darknessPercent: Int = 0, isBold: Boolean = false, shadowPercent: Int = 0) {
        if (this.currentFontId == fontId && this.currentFontSizeSp == fontSizeSp &&
            this.currentFontDarkness == darknessPercent && this.currentFontBold == isBold &&
            this.currentFontShadow == shadowPercent
        ) return
        this.currentFontId = fontId
        this.currentFontSizeSp = fontSizeSp
        this.currentFontDarkness = darknessPercent
        this.currentFontBold = isBold
        this.currentFontShadow = shadowPercent
        this.cachedTypeface = null
        notifyItemRangeChanged(0, items.size)
    }

    fun setTheme(newTheme: TerminalTheme) {
        if (this.theme == newTheme) return
        this.theme = newTheme
        cachedFontResId = Int.MIN_VALUE
        notifyItemRangeChanged(0, items.size)
    }

    private fun trimIfNeeded() {
        if (items.size > MAX_LOG_ITEMS) {
            val overflow = items.size - MAX_LOG_ITEMS
            items.subList(0, overflow).clear()
            notifyItemRangeRemoved(0, overflow)
        }
    }

    fun addItem(item: TerminalLogItem) {
        items.add(item)
        notifyItemInserted(items.size - 1)
        trimIfNeeded()
    }

    fun addItems(newItems: List<TerminalLogItem>) {
        if (newItems.isEmpty()) return
        val startPos = items.size
        items.addAll(newItems)
        notifyItemRangeInserted(startPos, newItems.size)
        trimIfNeeded()
    }

    fun updateLiveBlock(startIndex: Int, newItems: List<TerminalLogItem>) {
        if (startIndex !in 0..items.size) {
            addItems(newItems)
            return
        }
        val oldCount = items.size - startIndex
        val newCount = newItems.size
        val common = minOf(oldCount, newCount)

        for (i in 0 until common) {
            items[startIndex + i] = newItems[i]
        }
        if (common > 0) {
            notifyItemRangeChanged(startIndex, common)
        }

        if (newCount > oldCount) {
            val addStart = startIndex + oldCount
            items.addAll(newItems.subList(oldCount, newCount))
            notifyItemRangeInserted(addStart, newCount - oldCount)
        } else if (oldCount > newCount) {
            val removeCount = oldCount - newCount
            val removeStart = startIndex + newCount
            items.subList(removeStart, items.size).clear()
            notifyItemRangeRemoved(removeStart, removeCount)
        }
    }

    fun clear() {
        val count = items.size
        items.clear()
        notifyItemRangeRemoved(0, count)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemTerminalLogBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(private val binding: ItemTerminalLogBinding) :
        RecyclerView.ViewHolder(binding.root) {

        private var boundItem: TerminalLogItem? = null
        private var lastColor: Int = Int.MIN_VALUE

        init {
            binding.root.setOnClickListener {
                val item = boundItem ?: return@setOnClickListener
                when {
                    item.appModel != null -> onAppClicked(item.appModel)
                    item.actionCommand != null -> onActionCommand?.invoke(item.actionCommand)
                    else -> onItemClicked(item.text)
                }
            }

            binding.root.setOnLongClickListener {
                val item = boundItem ?: return@setOnLongClickListener false
                if (item.type == TerminalItemType.NOTIFICATION && item.canReply && item.notificationId != null) {
                    onNotificationReplyRequested?.invoke(item.notificationId)
                    true
                } else {
                    false
                }
            }
        }

        fun bind(item: TerminalLogItem) {
            boundItem = item
            binding.tvTerminalLog.text = item.text
            val tf = getTypeface(binding.tvTerminalLog.context)
            val style = if (currentFontBold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
            binding.tvTerminalLog.setTypeface(tf, style)
            val targetSizeSp = item.textSizeSp ?: currentFontSizeSp.toFloat()
            binding.tvTerminalLog.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, targetSizeSp)
            TerminalTheme.applyTextShadow(binding.tvTerminalLog, currentFontShadow)
            val baseColor = when (item.type) {
                TerminalItemType.COMMAND_ECHO -> theme.commandColor
                TerminalItemType.ERROR -> theme.errorColor
                TerminalItemType.BANNER -> theme.accentColor
                TerminalItemType.APP_ENTRY -> theme.promptColor
                TerminalItemType.SUCCESS -> theme.promptColor
                TerminalItemType.OUTPUT -> theme.textColor
                TerminalItemType.NOTIFICATION -> theme.textColor
            }
            val color = TerminalTheme.applyFontDarkness(baseColor, currentFontDarkness)
            if (color != lastColor) {
                lastColor = color
                binding.tvTerminalLog.setTextColor(color)
            }
        }
    }
}
