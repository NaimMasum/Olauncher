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
    private var cachedTypeface: android.graphics.Typeface? = null
    private var cachedFontResId: Int? = Int.MIN_VALUE
    private var currentFontId: String = "theme"
    private var currentFontSizeSp: Int = 12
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
        val targetSize = (fontSizeSp - 1).coerceAtLeast(9)
        if (this.currentFontId == fontId && this.currentFontSizeSp == targetSize &&
            this.currentFontDarkness == darknessPercent && this.currentFontBold == isBold &&
            this.currentFontShadow == shadowPercent
        ) return
        this.currentFontId = fontId
        this.currentFontSizeSp = targetSize
        this.currentFontDarkness = darknessPercent
        this.currentFontBold = isBold
        this.currentFontShadow = shadowPercent
        this.cachedTypeface = null
        notifyItemRangeChanged(0, suggestions.size)
    }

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
        cachedFontResId = Int.MIN_VALUE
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
            val tf = getTypeface(binding.tvSuggestion.context)
            val style = if (currentFontBold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
            binding.tvSuggestion.setTypeface(tf, style)
            binding.tvSuggestion.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, currentFontSizeSp.toFloat())
            TerminalTheme.applyTextShadow(binding.tvSuggestion, currentFontShadow)

            when {
                suggestion.isAction -> {
                    binding.tvSuggestion.setTextColor(TerminalTheme.applyFontDarkness(theme.promptColor, currentFontDarkness))
                    binding.tvSuggestion.background = actionBg?.constantState?.newDrawable()?.mutate() ?: actionBg
                }
                suggestion.isPinnedApp -> {
                    binding.tvSuggestion.setTextColor(TerminalTheme.applyFontDarkness(theme.textColor, currentFontDarkness))
                    binding.tvSuggestion.background = pinnedBg?.constantState?.newDrawable()?.mutate() ?: pinnedBg
                }
                else -> {
                    binding.tvSuggestion.setTextColor(TerminalTheme.applyFontDarkness(theme.textColor, currentFontDarkness))
                    binding.tvSuggestion.background = normalBg?.constantState?.newDrawable()?.mutate() ?: normalBg
                }
            }
        }
    }
}
