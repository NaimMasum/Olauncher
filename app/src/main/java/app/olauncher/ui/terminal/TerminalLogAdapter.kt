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
    private val onNotificationReplyRequested: ((Int) -> Unit)? = null
) : RecyclerView.Adapter<TerminalLogAdapter.ViewHolder>() {

    companion object {
        private const val MAX_LOG_ITEMS = 600
    }

    private val items = ArrayList<TerminalLogItem>()

    fun setTheme(newTheme: TerminalTheme) {
        if (this.theme == newTheme) return
        this.theme = newTheme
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
                if (item.appModel != null) {
                    onAppClicked(item.appModel)
                } else {
                    onItemClicked(item.text)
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
            val color = when (item.type) {
                TerminalItemType.COMMAND_ECHO -> theme.commandColor
                TerminalItemType.ERROR -> theme.errorColor
                TerminalItemType.BANNER -> theme.accentColor
                TerminalItemType.APP_ENTRY -> theme.promptColor
                TerminalItemType.SUCCESS -> theme.promptColor
                TerminalItemType.OUTPUT -> theme.textColor
                TerminalItemType.NOTIFICATION -> theme.textColor
            }
            if (color != lastColor) {
                lastColor = color
                binding.tvTerminalLog.setTextColor(color)
            }
        }
    }
}
