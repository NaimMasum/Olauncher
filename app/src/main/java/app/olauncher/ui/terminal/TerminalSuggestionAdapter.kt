package app.olauncher.ui.terminal

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import app.olauncher.databinding.ItemTerminalSuggestionBinding

data class TerminalSuggestion(
    val displayText: String,
    val commandToFill: String,
    val executeImmediately: Boolean = false,
    val isAction: Boolean = false,
    val isPinnedApp: Boolean = false
)

class TerminalSuggestionAdapter(
    private var theme: TerminalTheme,
    private val onSuggestionClicked: (TerminalSuggestion) -> Unit,
    private val onSuggestionLongClicked: ((TerminalSuggestion) -> Boolean)? = null
) : RecyclerView.Adapter<TerminalSuggestionAdapter.ViewHolder>() {

    private val suggestions = ArrayList<TerminalSuggestion>()

    private var actionBg: GradientDrawable? = null
    private var pinnedBg: GradientDrawable? = null
    private var normalBg: GradientDrawable? = null

    init {
        rebuildDrawables()
    }

    private fun rebuildDrawables() {
        actionBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f
            setColor((theme.promptColor and 0x00FFFFFF) or 0x22000000)
            setStroke(2, theme.promptColor)
        }
        pinnedBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f
            setColor((theme.promptColor and 0x00FFFFFF) or 0x18000000)
            setStroke(1, theme.promptColor)
        }
        normalBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f
            setColor((theme.secondaryColor and 0x00FFFFFF) or 0x33000000)
            setStroke(1, theme.secondaryColor)
        }
    }

    fun setTheme(newTheme: TerminalTheme) {
        if (this.theme == newTheme) return
        this.theme = newTheme
        rebuildDrawables()
        notifyItemRangeChanged(0, suggestions.size)
    }

    fun setSuggestions(newSuggestions: List<TerminalSuggestion>) {
        if (suggestions == newSuggestions) return
        suggestions.clear()
        suggestions.addAll(newSuggestions)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemTerminalSuggestionBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(suggestions[position])
    }

    override fun getItemCount(): Int = suggestions.size

    inner class ViewHolder(private val binding: ItemTerminalSuggestionBinding) :
        RecyclerView.ViewHolder(binding.root) {

        private var boundSuggestion: TerminalSuggestion? = null

        init {
            binding.root.setOnClickListener {
                boundSuggestion?.let(onSuggestionClicked)
            }

            binding.root.setOnLongClickListener {
                val s = boundSuggestion ?: return@setOnLongClickListener false
                onSuggestionLongClicked?.invoke(s) ?: false
            }
        }

        fun bind(suggestion: TerminalSuggestion) {
            boundSuggestion = suggestion
            binding.tvSuggestion.text = suggestion.displayText

            when {
                suggestion.isAction -> {
                    binding.tvSuggestion.setTextColor(theme.promptColor)
                    binding.tvSuggestion.background = actionBg?.constantState?.newDrawable()?.mutate() ?: actionBg
                }
                suggestion.isPinnedApp -> {
                    binding.tvSuggestion.setTextColor(theme.textColor)
                    binding.tvSuggestion.background = pinnedBg?.constantState?.newDrawable()?.mutate() ?: pinnedBg
                }
                else -> {
                    binding.tvSuggestion.setTextColor(theme.textColor)
                    binding.tvSuggestion.background = normalBg?.constantState?.newDrawable()?.mutate() ?: normalBg
                }
            }
        }
    }
}
