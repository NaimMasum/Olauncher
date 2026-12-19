package app.olauncher.ui.terminal

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import app.olauncher.R

data class TerminalTheme(
    val id: String,
    val displayName: String,
    val bgColor: Int,
    val textColor: Int,
    val promptColor: Int,
    val secondaryColor: Int,
    val errorColor: Int,
    val accentColor: Int = promptColor,
    val pathColor: Int = secondaryColor,
    val commandColor: Int = promptColor,
    val fontResId: Int? = null
) {
    fun resolveTypeface(context: Context, fontOverride: String? = null): Typeface {
        val selected = (fontOverride ?: app.olauncher.data.Prefs(context).terminalFont).trim()
        return when (selected.lowercase()) {
            "", "theme", "default" -> fontResId?.let {
                try {
                    ResourcesCompat.getFont(context, it)
                } catch (_: Exception) {
                    null
                }
            } ?: Typeface.MONOSPACE
            "mono", "monospace" -> Typeface.MONOSPACE
            "crt", "oldterminal", "vt323" -> loadResFont(context, R.font.old_terminal)
            "pressstart", "8bit", "arcade" -> loadResFont(context, R.font.press_start)
            "silkscreen", "pixel" -> loadResFont(context, R.font.silkscreen)
            "sharetech", "scifi", "hud" -> loadResFont(context, R.font.share_tech)
            "jetbrains", "jb" -> loadResFont(context, R.font.jetbrains_mono)
            "firacode", "fira" -> loadResFont(context, R.font.fira_code)
            "ibm", "ibmplex" -> loadResFont(context, R.font.ibm_plex_mono)
            "spacemono", "space" -> loadResFont(context, R.font.space_mono)
            "courier", "typewriter" -> loadResFont(context, R.font.courier_prime)
            "majormono", "major" -> loadResFont(context, R.font.major_mono)
            "sans", "sans-serif" -> Typeface.SANS_SERIF
            "serif" -> Typeface.SERIF
            else -> loadCustomFont(context, selected) ?: Typeface.MONOSPACE
        }
    }

    companion object {
        private val customFontCache = java.util.concurrent.ConcurrentHashMap<String, Typeface>()

        private fun loadResFont(context: Context, resId: Int): Typeface {
            return try {
                ResourcesCompat.getFont(context, resId) ?: Typeface.MONOSPACE
            } catch (_: Exception) {
                Typeface.MONOSPACE
            }
        }

        fun loadCustomFont(context: Context, fileName: String): Typeface? {
            customFontCache[fileName]?.let { return it }
            val fontFile = java.io.File(java.io.File(context.filesDir, "fonts"), fileName)
            if (!fontFile.exists() || !fontFile.isFile) return null
            return try {
                Typeface.createFromFile(fontFile).also { customFontCache[fileName] = it }
            } catch (_: Exception) {
                null
            }
        }

        fun clearCustomFontCache(fileName: String? = null) {
            if (fileName == null) customFontCache.clear() else customFontCache.remove(fileName)
        }

        fun applyFontDarkness(color: Int, darknessPercent: Int): Int {
            val d = darknessPercent.coerceIn(0, 90) / 100f
            return if (d <= 0f) color else androidx.core.graphics.ColorUtils.blendARGB(color, Color.BLACK, d)
        }

        fun applyTextShadow(tv: android.widget.TextView, shadowPercent: Int) {
            val pct = shadowPercent.coerceIn(0, 100)
            if (pct <= 0) {
                tv.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            } else {
                val radius = 1f + (pct / 100f) * 9f
                val offset = 0.5f + (pct / 100f) * 2.5f
                val alpha = ((pct / 100f) * 255).toInt().coerceIn(30, 255)
                tv.setShadowLayer(radius, offset, offset, Color.argb(alpha, 0, 0, 0))
            }
        }

        private var cachedCustomPaletteJson: String? = null
        private var cachedCustomTheme: TerminalTheme? = null

        fun loadCustomTheme(rawJson: String): TerminalTheme {
            if (rawJson == cachedCustomPaletteJson && cachedCustomTheme != null) {
                return cachedCustomTheme!!
            }
            val base = GREEN
            var bg = base.bgColor
            var text = base.textColor
            var prompt = base.promptColor
            var secondary = base.secondaryColor
            var error = base.errorColor
            var accent = base.accentColor
            var path = base.pathColor
            var command = base.commandColor
            if (rawJson.isNotBlank()) {
                try {
                    val obj = org.json.JSONObject(rawJson)
                    fun parseCol(key: String, fallback: Int): Int {
                        val hex = obj.optString(key, "")
                        return if (hex.isNotBlank()) Color.parseColor(hex) else fallback
                    }
                    bg = parseCol("bg", bg)
                    text = parseCol("text", text)
                    prompt = parseCol("prompt", prompt)
                    secondary = parseCol("secondary", secondary)
                    error = parseCol("error", error)
                    accent = parseCol("accent", accent)
                    path = parseCol("path", path)
                    command = parseCol("command", command)
                } catch (_: Exception) {}
            }
            return TerminalTheme(
                id = "custom",
                displayName = "Custom Palette",
                bgColor = bg,
                textColor = text,
                promptColor = prompt,
                secondaryColor = secondary,
                errorColor = error,
                accentColor = accent,
                pathColor = path,
                commandColor = command
            ).also {
                cachedCustomPaletteJson = rawJson
                cachedCustomTheme = it
            }
        }

        fun resolve(prefs: app.olauncher.data.Prefs): TerminalTheme {
            return if (prefs.terminalTheme.equals("custom", true)) {
                loadCustomTheme(prefs.terminalCustomPalette)
            } else {
                fromId(prefs.terminalTheme)
            }
        }
        // Classic Monochromes
        val GREEN = TerminalTheme(
            id = "green",
            displayName = "Matrix Green",
            bgColor = Color.parseColor("#0A0F0A"),
            textColor = Color.parseColor("#00FF66"),
            promptColor = Color.parseColor("#33FF88"),
            secondaryColor = Color.parseColor("#009933"),
            errorColor = Color.parseColor("#FF4D4D"),
            accentColor = Color.parseColor("#33FF88"),
            pathColor = Color.parseColor("#66FFAA"),
            commandColor = Color.parseColor("#00FF66")
        )

        val AMBER = TerminalTheme(
            id = "amber",
            displayName = "Retro Amber",
            bgColor = Color.parseColor("#120E06"),
            textColor = Color.parseColor("#FFB000"),
            promptColor = Color.parseColor("#FFCC33"),
            secondaryColor = Color.parseColor("#B37D00"),
            errorColor = Color.parseColor("#FF4D4D"),
            accentColor = Color.parseColor("#FFCC33"),
            pathColor = Color.parseColor("#FFE066"),
            commandColor = Color.parseColor("#FFB000")
        )

        val CYAN = TerminalTheme(
            id = "cyan",
            displayName = "Cyberpunk Cyan",
            bgColor = Color.parseColor("#061016"),
            textColor = Color.parseColor("#00F0FF"),
            promptColor = Color.parseColor("#66F5FF"),
            secondaryColor = Color.parseColor("#0099A6"),
            errorColor = Color.parseColor("#FF4D4D"),
            accentColor = Color.parseColor("#66F5FF"),
            pathColor = Color.parseColor("#80FFFF"),
            commandColor = Color.parseColor("#00F0FF")
        )

        val WHITE = TerminalTheme(
            id = "white",
            displayName = "Classic Monokai",
            bgColor = Color.parseColor("#141414"),
            textColor = Color.parseColor("#ECEFF4"),
            promptColor = Color.parseColor("#FFFFFF"),
            secondaryColor = Color.parseColor("#888888"),
            errorColor = Color.parseColor("#FF5555"),
            accentColor = Color.parseColor("#A6E22E"),
            pathColor = Color.parseColor("#66D9EF"),
            commandColor = Color.parseColor("#FD971F")
        )

        val RED = TerminalTheme(
            id = "red",
            displayName = "Hacker Red",
            bgColor = Color.parseColor("#140808"),
            textColor = Color.parseColor("#FF3344"),
            promptColor = Color.parseColor("#FF6677"),
            secondaryColor = Color.parseColor("#B31B2A"),
            errorColor = Color.parseColor("#FFAAAA"),
            accentColor = Color.parseColor("#FF6677"),
            pathColor = Color.parseColor("#FF8899"),
            commandColor = Color.parseColor("#FF3344")
        )

        // Mixed Color Themes
        val DRACULA = TerminalTheme(
            id = "dracula",
            displayName = "Dracula (Mixed)",
            bgColor = Color.parseColor("#282A36"),
            textColor = Color.parseColor("#F8F8F2"),
            promptColor = Color.parseColor("#50FA7B"),
            secondaryColor = Color.parseColor("#6272A4"),
            errorColor = Color.parseColor("#FF5555"),
            accentColor = Color.parseColor("#FF79C6"),
            pathColor = Color.parseColor("#8BE9FD"),
            commandColor = Color.parseColor("#F1FA8C")
        )

        val SYNTHWAVE = TerminalTheme(
            id = "synthwave",
            displayName = "Synthwave '84 (Mixed)",
            bgColor = Color.parseColor("#1A102F"),
            textColor = Color.parseColor("#00F0FF"),
            promptColor = Color.parseColor("#FF2A85"),
            secondaryColor = Color.parseColor("#8C71B8"),
            errorColor = Color.parseColor("#FE4450"),
            accentColor = Color.parseColor("#B042FF"),
            pathColor = Color.parseColor("#FFE600"),
            commandColor = Color.parseColor("#FF7EDB")
        )

        val TOKYO = TerminalTheme(
            id = "tokyo",
            displayName = "Tokyo Night (Mixed)",
            bgColor = Color.parseColor("#1A1B26"),
            textColor = Color.parseColor("#A9B1D6"),
            promptColor = Color.parseColor("#7DCFFF"),
            secondaryColor = Color.parseColor("#565F89"),
            errorColor = Color.parseColor("#F7768E"),
            accentColor = Color.parseColor("#BB9AF7"),
            pathColor = Color.parseColor("#FF9E64"),
            commandColor = Color.parseColor("#9ECE6A")
        )

        val NORD = TerminalTheme(
            id = "nord",
            displayName = "Nord Frost (Mixed)",
            bgColor = Color.parseColor("#2E3440"),
            textColor = Color.parseColor("#ECEFF4"),
            promptColor = Color.parseColor("#88C0D0"),
            secondaryColor = Color.parseColor("#4C566A"),
            errorColor = Color.parseColor("#BF616A"),
            accentColor = Color.parseColor("#EBCB8B"),
            pathColor = Color.parseColor("#A3BE8C"),
            commandColor = Color.parseColor("#81A1C1")
        )

        val GRUVBOX = TerminalTheme(
            id = "gruvbox",
            displayName = "Gruvbox Retro (Mixed)",
            bgColor = Color.parseColor("#282828"),
            textColor = Color.parseColor("#EBDBB2"),
            promptColor = Color.parseColor("#8EC07C"),
            secondaryColor = Color.parseColor("#928374"),
            errorColor = Color.parseColor("#FB4934"),
            accentColor = Color.parseColor("#FE8019"),
            pathColor = Color.parseColor("#FABD2F"),
            commandColor = Color.parseColor("#B8BB26")
        )

        val SOLARIZED = TerminalTheme(
            id = "solarized",
            displayName = "Solarized Dark (Mixed)",
            bgColor = Color.parseColor("#002B36"),
            textColor = Color.parseColor("#839496"),
            promptColor = Color.parseColor("#B58900"),
            secondaryColor = Color.parseColor("#586E75"),
            errorColor = Color.parseColor("#DC322F"),
            accentColor = Color.parseColor("#6C71C4"),
            pathColor = Color.parseColor("#268BD2"),
            commandColor = Color.parseColor("#2AA198")
        )

        val CYBERPUNK = TerminalTheme(
            id = "cyberpunk",
            displayName = "Cyberpunk Neon",
            bgColor = Color.parseColor("#0D0221"),
            textColor = Color.parseColor("#FFE600"),
            promptColor = Color.parseColor("#FF007F"),
            secondaryColor = Color.parseColor("#382457"),
            errorColor = Color.parseColor("#FF3344"),
            accentColor = Color.parseColor("#7122FA"),
            pathColor = Color.parseColor("#00F0FF"),
            commandColor = Color.parseColor("#05FFA1")
        )

        val ONEDARK = TerminalTheme(
            id = "onedark",
            displayName = "One Dark Pro",
            bgColor = Color.parseColor("#1E1E24"),
            textColor = Color.parseColor("#ABB2BF"),
            promptColor = Color.parseColor("#98C379"),
            secondaryColor = Color.parseColor("#5C6370"),
            errorColor = Color.parseColor("#E06C75"),
            accentColor = Color.parseColor("#61AFEF"),
            pathColor = Color.parseColor("#E5C07B"),
            commandColor = Color.parseColor("#C678DD")
        )

        val CATPPUCCIN = TerminalTheme(
            id = "catppuccin",
            displayName = "Catppuccin Mocha",
            bgColor = Color.parseColor("#1E1E2E"),
            textColor = Color.parseColor("#CDD6F4"),
            promptColor = Color.parseColor("#A6E3A1"),
            secondaryColor = Color.parseColor("#6C7086"),
            errorColor = Color.parseColor("#F38BA8"),
            accentColor = Color.parseColor("#CBA6F7"),
            pathColor = Color.parseColor("#89B4FA"),
            commandColor = Color.parseColor("#F9E2AF")
        )

        val LATTE = TerminalTheme(
            id = "latte",
            displayName = "Catppuccin Latte (Light)",
            bgColor = Color.parseColor("#EFF1F5"),
            textColor = Color.parseColor("#4C4F69"),
            promptColor = Color.parseColor("#40A02B"),
            secondaryColor = Color.parseColor("#9CA0B0"),
            errorColor = Color.parseColor("#D20F39"),
            accentColor = Color.parseColor("#1E66F5"),
            pathColor = Color.parseColor("#8839EF"),
            commandColor = Color.parseColor("#FE640B")
        )

        val GITHUB = TerminalTheme(
            id = "github",
            displayName = "GitHub Dark",
            bgColor = Color.parseColor("#0D1117"),
            textColor = Color.parseColor("#C9D1D9"),
            promptColor = Color.parseColor("#58A6FF"),
            secondaryColor = Color.parseColor("#484F58"),
            errorColor = Color.parseColor("#F85149"),
            accentColor = Color.parseColor("#3FB950"),
            pathColor = Color.parseColor("#F0883E"),
            commandColor = Color.parseColor("#A371F7")
        )

        val POWERSHELL = TerminalTheme(
            id = "powershell",
            displayName = "PowerShell Deep Blue",
            bgColor = Color.parseColor("#012456"),
            textColor = Color.parseColor("#EEEDF0"),
            promptColor = Color.parseColor("#FFFF00"),
            secondaryColor = Color.parseColor("#4169E1"),
            errorColor = Color.parseColor("#FF5555"),
            accentColor = Color.parseColor("#00FFFF"),
            pathColor = Color.parseColor("#00FF7F"),
            commandColor = Color.parseColor("#FFFFFF")
        )

        val UBUNTU = TerminalTheme(
            id = "ubuntu",
            displayName = "Ubuntu Aubergine",
            bgColor = Color.parseColor("#300A24"),
            textColor = Color.parseColor("#FFFFFF"),
            promptColor = Color.parseColor("#4E9A06"),
            secondaryColor = Color.parseColor("#77216F"),
            errorColor = Color.parseColor("#CC0000"),
            accentColor = Color.parseColor("#E95420"),
            pathColor = Color.parseColor("#729FCF"),
            commandColor = Color.parseColor("#FCE94F")
        )

        val SOLARIZED_LIGHT = TerminalTheme(
            id = "solarizedlight",
            displayName = "Solarized Light",
            bgColor = Color.parseColor("#FDF6E3"),
            textColor = Color.parseColor("#657B83"),
            promptColor = Color.parseColor("#859900"),
            secondaryColor = Color.parseColor("#93A1A1"),
            errorColor = Color.parseColor("#DC322F"),
            accentColor = Color.parseColor("#268BD2"),
            pathColor = Color.parseColor("#B58900"),
            commandColor = Color.parseColor("#CB4B16")
        )

        val OUTRUN = TerminalTheme(
            id = "outrun",
            displayName = "Outrun Sunset",
            bgColor = Color.parseColor("#1F0E1E"),
            textColor = Color.parseColor("#FFD285"),
            promptColor = Color.parseColor("#FF5E8A"),
            secondaryColor = Color.parseColor("#6B3B60"),
            errorColor = Color.parseColor("#FF3366"),
            accentColor = Color.parseColor("#FF9900"),
            pathColor = Color.parseColor("#FF007F"),
            commandColor = Color.parseColor("#00F0FF")
        )

        val EMERALD = TerminalTheme(
            id = "emerald",
            displayName = "Hacker Emerald",
            bgColor = Color.parseColor("#021414"),
            textColor = Color.parseColor("#2EE59D"),
            promptColor = Color.parseColor("#00F5B4"),
            secondaryColor = Color.parseColor("#0F5245"),
            errorColor = Color.parseColor("#FF4D6D"),
            accentColor = Color.parseColor("#00D2FF"),
            pathColor = Color.parseColor("#70FFD4"),
            commandColor = Color.parseColor("#2EE59D")
        )

        val AYU = TerminalTheme(
            id = "ayu",
            displayName = "Ayu Mirage",
            bgColor = Color.parseColor("#1F2430"),
            textColor = Color.parseColor("#CBCCC6"),
            promptColor = Color.parseColor("#FFCC66"),
            secondaryColor = Color.parseColor("#707A8C"),
            errorColor = Color.parseColor("#F28779"),
            accentColor = Color.parseColor("#73D0FF"),
            pathColor = Color.parseColor("#FFA759"),
            commandColor = Color.parseColor("#BAE67E")
        )

        val KANAGAWA = TerminalTheme(
            id = "kanagawa",
            displayName = "Kanagawa Wave",
            bgColor = Color.parseColor("#1F1F28"),
            textColor = Color.parseColor("#DCD7BA"),
            promptColor = Color.parseColor("#98BB6C"),
            secondaryColor = Color.parseColor("#727169"),
            errorColor = Color.parseColor("#C34043"),
            accentColor = Color.parseColor("#7E9CD8"),
            pathColor = Color.parseColor("#FFA066"),
            commandColor = Color.parseColor("#957FB8")
        )

        val ROSE_PINE = TerminalTheme(
            id = "rosepine",
            displayName = "Rosé Pine",
            bgColor = Color.parseColor("#191724"),
            textColor = Color.parseColor("#E0DEF4"),
            promptColor = Color.parseColor("#EBBCBA"),
            secondaryColor = Color.parseColor("#6E6A86"),
            errorColor = Color.parseColor("#EB6F92"),
            accentColor = Color.parseColor("#31748F"),
            pathColor = Color.parseColor("#F6C177"),
            commandColor = Color.parseColor("#9CCFD8")
        )

        val AMOLED = TerminalTheme(
            id = "amoled",
            displayName = "AMOLED Pure Black",
            bgColor = Color.parseColor("#000000"),
            textColor = Color.parseColor("#F5F5F5"),
            promptColor = Color.parseColor("#00FF88"),
            secondaryColor = Color.parseColor("#666666"),
            errorColor = Color.parseColor("#FF4444"),
            accentColor = Color.parseColor("#00D4FF"),
            pathColor = Color.parseColor("#66FFAA"),
            commandColor = Color.parseColor("#FFFFFF")
        )

        val CRIMSON_AMOLED = TerminalTheme(
            id = "crimson",
            displayName = "Crimson AMOLED",
            bgColor = Color.parseColor("#000000"),
            textColor = Color.parseColor("#F2E9E9"),
            promptColor = Color.parseColor("#FF1E38"),
            secondaryColor = Color.parseColor("#7A2832"),
            errorColor = Color.parseColor("#FF5566"),
            accentColor = Color.parseColor("#FF4D5A"),
            pathColor = Color.parseColor("#FF8590"),
            commandColor = Color.parseColor("#FFFFFF")
        )

        val EVERFOREST = TerminalTheme(
            id = "everforest",
            displayName = "Everforest Dark",
            bgColor = Color.parseColor("#2D353B"),
            textColor = Color.parseColor("#D3C6AA"),
            promptColor = Color.parseColor("#A7C080"),
            secondaryColor = Color.parseColor("#859289"),
            errorColor = Color.parseColor("#E67E80"),
            accentColor = Color.parseColor("#83C092"),
            pathColor = Color.parseColor("#7FBBB3"),
            commandColor = Color.parseColor("#DBBC7F")
        )

        val COBALT2 = TerminalTheme(
            id = "cobalt2",
            displayName = "Cobalt2",
            bgColor = Color.parseColor("#193549"),
            textColor = Color.parseColor("#FFFFFF"),
            promptColor = Color.parseColor("#FFC600"),
            secondaryColor = Color.parseColor("#0088FF"),
            errorColor = Color.parseColor("#FF628C"),
            accentColor = Color.parseColor("#80FFBB"),
            pathColor = Color.parseColor("#FF9D00"),
            commandColor = Color.parseColor("#9EFFFF")
        )

        val PALENIGHT = TerminalTheme(
            id = "palenight",
            displayName = "Material Palenight",
            bgColor = Color.parseColor("#292D3E"),
            textColor = Color.parseColor("#A6ACCD"),
            promptColor = Color.parseColor("#C792EA"),
            secondaryColor = Color.parseColor("#676E95"),
            errorColor = Color.parseColor("#FF5370"),
            accentColor = Color.parseColor("#89DDFF"),
            pathColor = Color.parseColor("#82AAFF"),
            commandColor = Color.parseColor("#C3E88D")
        )

        val NIGHT_OWL = TerminalTheme(
            id = "nightowl",
            displayName = "Night Owl",
            bgColor = Color.parseColor("#011627"),
            textColor = Color.parseColor("#D6DEEB"),
            promptColor = Color.parseColor("#ADDB67"),
            secondaryColor = Color.parseColor("#5F7E97"),
            errorColor = Color.parseColor("#EF5350"),
            accentColor = Color.parseColor("#C792EA"),
            pathColor = Color.parseColor("#7FDBCA"),
            commandColor = Color.parseColor("#ECC48D")
        )

        val HORIZON = TerminalTheme(
            id = "horizon",
            displayName = "Horizon Dark",
            bgColor = Color.parseColor("#1C1E26"),
            textColor = Color.parseColor("#D5D8DA"),
            promptColor = Color.parseColor("#E95678"),
            secondaryColor = Color.parseColor("#6C6F93"),
            errorColor = Color.parseColor("#F43E5C"),
            accentColor = Color.parseColor("#25B0BC"),
            pathColor = Color.parseColor("#FAB795"),
            commandColor = Color.parseColor("#FAC29A")
        )

        val OCEANIC_NEXT = TerminalTheme(
            id = "oceanic",
            displayName = "Oceanic Next",
            bgColor = Color.parseColor("#1B2B34"),
            textColor = Color.parseColor("#CDD3DE"),
            promptColor = Color.parseColor("#99C794"),
            secondaryColor = Color.parseColor("#65737E"),
            errorColor = Color.parseColor("#EC5F67"),
            accentColor = Color.parseColor("#5FB3B3"),
            pathColor = Color.parseColor("#6699CC"),
            commandColor = Color.parseColor("#FAC863")
        )

        val KALI = TerminalTheme(
            id = "kali",
            displayName = "Kali Linux",
            bgColor = Color.parseColor("#0A0E14"),
            textColor = Color.parseColor("#E6EDF3"),
            promptColor = Color.parseColor("#2F81F7"),
            secondaryColor = Color.parseColor("#4D5566"),
            errorColor = Color.parseColor("#FF3E3E"),
            accentColor = Color.parseColor("#367BF0"),
            pathColor = Color.parseColor("#59C2FF"),
            commandColor = Color.parseColor("#7FD962")
        )

        val ARCH = TerminalTheme(
            id = "arch",
            displayName = "Arch Linux",
            bgColor = Color.parseColor("#0F1419"),
            textColor = Color.parseColor("#E5E9F0"),
            promptColor = Color.parseColor("#1793D1"),
            secondaryColor = Color.parseColor("#4C566A"),
            errorColor = Color.parseColor("#BF616A"),
            accentColor = Color.parseColor("#33B5E5"),
            pathColor = Color.parseColor("#88C0D0"),
            commandColor = Color.parseColor("#A3BE8C")
        )

        val VAPORWAVE = TerminalTheme(
            id = "vaporwave",
            displayName = "Vaporwave Pastel",
            bgColor = Color.parseColor("#1B102E"),
            textColor = Color.parseColor("#FFCCF9"),
            promptColor = Color.parseColor("#01CDFE"),
            secondaryColor = Color.parseColor("#8A6FA8"),
            errorColor = Color.parseColor("#FF71CE"),
            accentColor = Color.parseColor("#B967FF"),
            pathColor = Color.parseColor("#FFFB96"),
            commandColor = Color.parseColor("#05FFA1")
        )

        val SHADES_OF_PURPLE = TerminalTheme(
            id = "purple",
            displayName = "Shades of Purple",
            bgColor = Color.parseColor("#2D2B55"),
            textColor = Color.parseColor("#FFFFFF"),
            promptColor = Color.parseColor("#FAD000"),
            secondaryColor = Color.parseColor("#A599E9"),
            errorColor = Color.parseColor("#EC3A37"),
            accentColor = Color.parseColor("#FF9D00"),
            pathColor = Color.parseColor("#9EFFFF"),
            commandColor = Color.parseColor("#3AD900")
        )

        val TOKYO_STORM = TerminalTheme(
            id = "tokyostorm",
            displayName = "Tokyo Night Storm",
            bgColor = Color.parseColor("#24283B"),
            textColor = Color.parseColor("#C0CAF5"),
            promptColor = Color.parseColor("#7AA2F7"),
            secondaryColor = Color.parseColor("#565F89"),
            errorColor = Color.parseColor("#F7768E"),
            accentColor = Color.parseColor("#BB9AF7"),
            pathColor = Color.parseColor("#7DCFFF"),
            commandColor = Color.parseColor("#9ECE6A")
        )

        val GRUVBOX_LIGHT = TerminalTheme(
            id = "gruvboxlight",
            displayName = "Gruvbox Light",
            bgColor = Color.parseColor("#FBF1C7"),
            textColor = Color.parseColor("#3C3836"),
            promptColor = Color.parseColor("#79740E"),
            secondaryColor = Color.parseColor("#928374"),
            errorColor = Color.parseColor("#9D0006"),
            accentColor = Color.parseColor("#B57614"),
            pathColor = Color.parseColor("#AF3A03"),
            commandColor = Color.parseColor("#076678")
        )

        val MIDNIGHT_GOLD = TerminalTheme(
            id = "gold",
            displayName = "Midnight Gold",
            bgColor = Color.parseColor("#0B0B0F"),
            textColor = Color.parseColor("#F4EBD0"),
            promptColor = Color.parseColor("#D4AF37"),
            secondaryColor = Color.parseColor("#7A6A42"),
            errorColor = Color.parseColor("#E05252"),
            accentColor = Color.parseColor("#FFD700"),
            pathColor = Color.parseColor("#E6C27A"),
            commandColor = Color.parseColor("#FFF0B3")
        )

        val WINTER_IS_COMING = TerminalTheme(
            id = "winter",
            displayName = "Winter Is Coming",
            bgColor = Color.parseColor("#011627"),
            textColor = Color.parseColor("#D6DEEB"),
            promptColor = Color.parseColor("#82AAFF"),
            secondaryColor = Color.parseColor("#5F7E97"),
            errorColor = Color.parseColor("#EF5350"),
            accentColor = Color.parseColor("#219FD5"),
            pathColor = Color.parseColor("#7FDBCA"),
            commandColor = Color.parseColor("#F78C6C")
        )

        val OLD_TERMINAL = TerminalTheme(
            id = "oldterminal",
            displayName = "Old Computer Terminal (CRT)",
            bgColor = Color.parseColor("#020802"),
            textColor = Color.parseColor("#33FF33"),
            promptColor = Color.parseColor("#66FF66"),
            secondaryColor = Color.parseColor("#1B8A1B"),
            errorColor = Color.parseColor("#FF5533"),
            accentColor = Color.parseColor("#55FF55"),
            pathColor = Color.parseColor("#88FF88"),
            commandColor = Color.parseColor("#AAFFAA"),
            fontResId = R.font.old_terminal
        )

        val KALI_ZSH = TerminalTheme(
            id = "kalizsh",
            displayName = "Kali Zsh (Image Style)",
            bgColor = Color.parseColor("#08141E"),
            textColor = Color.parseColor("#E6F1F8"),
            promptColor = Color.parseColor("#4DA6FF"),
            secondaryColor = Color.parseColor("#4D7A99"),
            errorColor = Color.parseColor("#FF5555"),
            accentColor = Color.parseColor("#00D4FF"),
            pathColor = Color.parseColor("#FFFFFF"),
            commandColor = Color.parseColor("#AEE6FF")
        )

        fun fromId(id: String): TerminalTheme {
            return when (id.lowercase().trim()) {
                "amber" -> AMBER
                "cyan" -> CYAN
                "white", "monokai" -> WHITE
                "red" -> RED
                "dracula" -> DRACULA
                "synthwave", "80s", "neon" -> SYNTHWAVE
                "tokyo", "tokyonight" -> TOKYO
                "nord", "frost" -> NORD
                "gruvbox" -> GRUVBOX
                "solarized" -> SOLARIZED
                "cyberpunk" -> CYBERPUNK
                "onedark", "atom" -> ONEDARK
                "catppuccin", "mocha" -> CATPPUCCIN
                "latte", "light" -> LATTE
                "github", "ghdark" -> GITHUB
                "powershell", "ps", "blue" -> POWERSHELL
                "ubuntu" -> UBUNTU
                "solarizedlight", "solarlight" -> SOLARIZED_LIGHT
                "outrun", "sunset" -> OUTRUN
                "emerald", "ghost" -> EMERALD
                "ayu", "mirage" -> AYU
                "kanagawa", "wave" -> KANAGAWA
                "rosepine", "rose" -> ROSE_PINE
                "amoled", "black" -> AMOLED
                "crimson", "crimsonamoled" -> CRIMSON_AMOLED
                "everforest" -> EVERFOREST
                "cobalt2", "cobalt" -> COBALT2
                "palenight" -> PALENIGHT
                "nightowl" -> NIGHT_OWL
                "horizon" -> HORIZON
                "oceanic", "oceanicnext" -> OCEANIC_NEXT
                "kali" -> KALI
                "arch" -> ARCH
                "vaporwave" -> VAPORWAVE
                "purple", "shadesofpurple" -> SHADES_OF_PURPLE
                "tokyostorm", "storm" -> TOKYO_STORM
                "gruvboxlight" -> GRUVBOX_LIGHT
                "gold", "midnightgold" -> MIDNIGHT_GOLD
                "winter" -> WINTER_IS_COMING
                "oldterminal", "crt", "retro", "vt323" -> OLD_TERMINAL
                "kalizsh", "zsh" -> KALI_ZSH
                else -> GREEN
            }
        }

        val ALL_THEMES = listOf(
            GREEN, KALI_ZSH, OLD_TERMINAL, AMBER, CYAN, WHITE, RED,
            AMOLED, CRIMSON_AMOLED, MIDNIGHT_GOLD,
            DRACULA, SYNTHWAVE, TOKYO, TOKYO_STORM, NORD,
            GRUVBOX, GRUVBOX_LIGHT, SOLARIZED, SOLARIZED_LIGHT,
            CYBERPUNK, ONEDARK, CATPPUCCIN, LATTE,
            GITHUB, POWERSHELL, UBUNTU, KALI, ARCH,
            OUTRUN, EMERALD, AYU, KANAGAWA, ROSE_PINE,
            EVERFOREST, COBALT2, PALENIGHT, NIGHT_OWL,
            HORIZON, OCEANIC_NEXT, VAPORWAVE, SHADES_OF_PURPLE,
            WINTER_IS_COMING
        )
    }
}
