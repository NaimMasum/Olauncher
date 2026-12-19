package app.olauncher.ui.terminal

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import app.olauncher.R

class TerminalKeyboardView(
    private val rootView: View,
    private val onSendInput: (String) -> Unit,
    private val onSendBackspace: () -> Unit,
    private val onEnterPressed: () -> Unit,
    private val onTabPressed: () -> Unit,
    private val onAppsPressed: () -> Unit,
    private val onCtrlCPressed: () -> Unit = {},
    private val onCtrlKeyPressed: (Char) -> Unit = {},
    private val onUpPressed: () -> Unit = {},
    private val onDownPressed: () -> Unit = {},
    private val onEscPressed: () -> Unit = {},
    private val onLeftPressed: () -> Unit = {},
    private val onRightPressed: () -> Unit = {},
    private val onKeyLongPressed: (String) -> Boolean = { false }
) {

    private data class LetterKeyHolder(
        val view: TextView,
        val letter: String,
        val upper: String,
        val sym: String
    )

    private val allKeys = mutableListOf<TextView>()
    private val accessoryKeys = mutableListOf<TextView>()
    private val cachedLetterKeys = mutableListOf<LetterKeyHolder>()

    private var currentTheme: TerminalTheme? = null
    private var isShifted = false
    private var isCapsLock = false
    private var isSymbolsMode = false
    private var isCtrlActive = false
    private var lastShiftPressTime = 0L

    private val mainHandler = Handler(Looper.getMainLooper())

    // Fast drawables for Shift, Sym, and Ctrl active/normal states
    private var shiftNormalDrawable: Drawable? = null
    private var shiftActiveDrawable: Drawable? = null
    private var symNormalDrawable: Drawable? = null
    private var symActiveDrawable: Drawable? = null
    private var ctrlNormalDrawable: Drawable? = null
    private var ctrlActiveDrawable: Drawable? = null

    private val shiftKeyView: TextView? by lazy { rootView.findViewById(R.id.key_shift) }
    private val symKeyView: TextView? by lazy { rootView.findViewById(R.id.key_sym) }
    private val ctrlKeyView: TextView? by lazy { rootView.findViewById(R.id.key_ctrl) }

    init {
        setupAccessoryKeys()
        setupNumberKeys()
        setupLetterKeys()
        setupBottomKeys()
        setupControlKeys()
        updateKeyboardDisplay()
    }

    private fun performFastHaptic(view: View, isLong: Boolean = false) {
        val flags = HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING or HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
        val constant = if (isLong) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP
        view.performHapticFeedback(constant, flags)
    }

    private fun isInsideView(view: View, event: MotionEvent): Boolean {
        return event.x >= 0 && event.x <= view.width && event.y >= 0 && event.y <= view.height
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindInstantKey(view: TextView, action: () -> Unit) {
        allKeys.add(view)
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    performFastHaptic(v, false)
                    action()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isInsideView(v, event)) {
                        v.isPressed = false
                    }
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindRepeatingKey(
        view: TextView,
        initialDelayMs: Long = 200L,
        repeatIntervalMs: Long = 35L,
        action: () -> Unit
    ) {
        allKeys.add(view)
        var isHeld = false
        val repeatRunnable = object : Runnable {
            override fun run() {
                if (isHeld) {
                    performFastHaptic(view, false)
                    action()
                    mainHandler.postDelayed(this, repeatIntervalMs)
                }
            }
        }

        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    isHeld = true
                    performFastHaptic(v, false)
                    action()
                    mainHandler.removeCallbacks(repeatRunnable)
                    mainHandler.postDelayed(repeatRunnable, initialDelayMs)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    isHeld = false
                    mainHandler.removeCallbacks(repeatRunnable)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isInsideView(v, event)) {
                        v.isPressed = false
                        isHeld = false
                        mainHandler.removeCallbacks(repeatRunnable)
                    }
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindTapAndHoldKey(
        view: TextView,
        tapChar: String,
        holdChar: String,
        holdThresholdMs: Long = 260L
    ) {
        allKeys.add(view)
        var longPressed = false
        val longPressRunnable = Runnable {
            longPressed = true
            performFastHaptic(view, true)
            // Replace the instantly-typed tapChar with holdChar or launch app if keycap assigned
            deleteLastChar()
            val handled = if (!isSymbolsMode) onKeyLongPressed(tapChar.lowercase()) else false
            if (handled) {
                animateKeycapTrigger(view)
            } else {
                appendChar(holdChar)
            }
        }

        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    longPressed = false
                    performFastHaptic(v, false)
                    appendChar(tapChar)
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.postDelayed(longPressRunnable, holdThresholdMs)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    mainHandler.removeCallbacks(longPressRunnable)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isInsideView(v, event)) {
                        v.isPressed = false
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun setupAccessoryKeys() {
        val instantAccessories = listOf(
            R.id.key_esc to { onEscPressed() },
            R.id.key_tab to { onTabPressed() },
            R.id.key_pipe to { appendChar("| ") },
            R.id.key_tilde to { appendChar("~") }
        )

        for ((id, action) in instantAccessories) {
            rootView.findViewById<TextView>(id)?.let { tv ->
                accessoryKeys.add(tv)
                bindInstantKey(tv, action)
            }
        }

        // CTRL modifier toggle
        ctrlKeyView?.let { ctrl ->
            accessoryKeys.add(ctrl)
            bindInstantKey(ctrl) {
                isCtrlActive = !isCtrlActive
                updateKeyboardDisplay()
            }
        }

        // Repeating arrow navigation keys (hold down to smoothly move/scroll)
        val repeatingArrows = listOf(
            R.id.key_up to { onUpPressed() },
            R.id.key_down to { onDownPressed() },
            R.id.key_left to { onLeftPressed() },
            R.id.key_right to { onRightPressed() }
        )

        for ((id, action) in repeatingArrows) {
            rootView.findViewById<TextView>(id)?.let { tv ->
                accessoryKeys.add(tv)
                bindRepeatingKey(tv, initialDelayMs = 220L, repeatIntervalMs = 45L, action = action)
            }
        }
    }

    private fun setupNumberKeys() {
        val numberSymbols = listOf(
            Triple(R.id.key_1, "1", "!"),
            Triple(R.id.key_2, "2", "@"),
            Triple(R.id.key_3, "3", "#"),
            Triple(R.id.key_4, "4", "$"),
            Triple(R.id.key_5, "5", "%"),
            Triple(R.id.key_6, "6", "^"),
            Triple(R.id.key_7, "7", "&"),
            Triple(R.id.key_8, "8", "*"),
            Triple(R.id.key_9, "9", "("),
            Triple(R.id.key_0, "0", ")")
        )

        for ((id, num, sym) in numberSymbols) {
            rootView.findViewById<TextView>(id)?.let { tv ->
                // Instant tap response on ACTION_DOWN, hold converts to symbol
                bindTapAndHoldKey(tv, tapChar = num, holdChar = sym, holdThresholdMs = 260L)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupLetterKeys() {
        val letterKeyData = listOf(
            // Row 2
            Triple(R.id.key_q, "q", "!"),
            Triple(R.id.key_w, "w", "@"),
            Triple(R.id.key_e, "e", "#"),
            Triple(R.id.key_r, "r", "$"),
            Triple(R.id.key_t, "t", "%"),
            Triple(R.id.key_y, "y", "^"),
            Triple(R.id.key_u, "u", "&"),
            Triple(R.id.key_i, "i", "("),
            Triple(R.id.key_o, "o", ")"),
            Triple(R.id.key_p, "p", "*"),
            // Row 3
            Triple(R.id.key_a, "a", "+"),
            Triple(R.id.key_s, "s", "="),
            Triple(R.id.key_d, "d", "\\"),
            Triple(R.id.key_f, "f", ":"),
            Triple(R.id.key_g, "g", ";"),
            Triple(R.id.key_h, "h", "\""),
            Triple(R.id.key_j, "j", "'"),
            Triple(R.id.key_k, "k", "`"),
            Triple(R.id.key_l, "l", "~"),
            // Row 4
            Triple(R.id.key_z, "z", "["),
            Triple(R.id.key_x, "x", "]"),
            Triple(R.id.key_c, "c", "{"),
            Triple(R.id.key_v, "v", "}"),
            Triple(R.id.key_b, "b", "<"),
            Triple(R.id.key_n, "n", ">"),
            Triple(R.id.key_m, "m", "?")
        )

        for ((id, letter, sym) in letterKeyData) {
            rootView.findViewById<TextView>(id)?.let { tv ->
                allKeys.add(tv)
                val holder = LetterKeyHolder(
                    view = tv,
                    letter = letter,
                    upper = letter.uppercase(),
                    sym = sym
                )
                cachedLetterKeys.add(holder)

                var longPressed = false
                val longPressRunnable = Runnable {
                    if (!isCtrlActive && !isSymbolsMode) {
                        val handled = onKeyLongPressed(holder.letter.lowercase())
                        if (handled) {
                            longPressed = true
                            performFastHaptic(tv, isLong = true)
                            deleteLastChar()
                            animateKeycapTrigger(tv)
                        }
                    }
                }

                // Instant firing on ACTION_DOWN, hold triggers keycap quick launch
                tv.setOnTouchListener { v, event ->
                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            v.isPressed = true
                            longPressed = false
                            performFastHaptic(v, false)
                            if (isCtrlActive) {
                                isCtrlActive = false
                                updateKeyboardDisplay()
                                val ch = holder.letter.lowercase().firstOrNull() ?: 'c'
                                onCtrlKeyPressed(ch)
                                if (ch == 'c') {
                                    onCtrlCPressed()
                                }
                            } else if (isSymbolsMode) {
                                appendChar(sym)
                            } else {
                                val charToAppend = if (isShifted) holder.upper else holder.letter
                                appendChar(charToAppend)
                                if (isShifted && !isCapsLock) {
                                    isShifted = false
                                    updateKeyboardDisplay()
                                }
                                mainHandler.removeCallbacks(longPressRunnable)
                                mainHandler.postDelayed(longPressRunnable, 350L)
                            }
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            v.isPressed = false
                            mainHandler.removeCallbacks(longPressRunnable)
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (!isInsideView(v, event)) {
                                v.isPressed = false
                                mainHandler.removeCallbacks(longPressRunnable)
                            }
                            true
                        }
                        else -> false
                    }
                }
            }
        }
    }

    private fun setupBottomKeys() {
        // Space
        rootView.findViewById<TextView>(R.id.key_space)?.let { space ->
            bindInstantKey(space) { appendChar(" ") }
        }

        // Dash (-) with instant tap and hold for --
        rootView.findViewById<TextView>(R.id.key_dash)?.let { dash ->
            bindTapAndHoldKey(dash, tapChar = "-", holdChar = "--", holdThresholdMs = 260L)
        }

        // Dot (.) with instant tap and hold for ..
        rootView.findViewById<TextView>(R.id.key_dot)?.let { dot ->
            bindTapAndHoldKey(dot, tapChar = ".", holdChar = "..", holdThresholdMs = 260L)
        }

        // Slash (/)
        rootView.findViewById<TextView>(R.id.key_slash)?.let { slash ->
            bindInstantKey(slash) { appendChar("/") }
        }

        // Apps
        rootView.findViewById<TextView>(R.id.key_apps)?.let { apps ->
            accessoryKeys.add(apps)
            bindInstantKey(apps) { onAppsPressed() }
        }

        // Enter
        rootView.findViewById<TextView>(R.id.key_enter)?.let { enter ->
            accessoryKeys.add(enter)
            bindInstantKey(enter) { onEnterPressed() }
        }
    }

    private fun setupControlKeys() {
        // Shift key
        shiftKeyView?.let { shift ->
            bindInstantKey(shift) {
                if (isSymbolsMode) {
                    appendChar("_")
                } else {
                    val now = SystemClock.uptimeMillis()
                    if (isCapsLock) {
                        isCapsLock = false
                        isShifted = false
                    } else if (isShifted) {
                        if (now - lastShiftPressTime < 320) {
                            isCapsLock = true
                            isShifted = true
                        } else {
                            isShifted = false
                        }
                    } else {
                        isShifted = true
                        lastShiftPressTime = now
                    }
                    updateKeyboardDisplay()
                }
            }
        }

        // Symbols toggle key (?123 / ABC)
        symKeyView?.let { sym ->
            bindInstantKey(sym) {
                isSymbolsMode = !isSymbolsMode
                if (isSymbolsMode) {
                    isShifted = false
                    isCapsLock = false
                }
                updateKeyboardDisplay()
            }
        }

        // Backspace with snappy hold-to-repeat (200ms initial, 35ms repeat)
        rootView.findViewById<TextView>(R.id.key_backspace)?.let { backspace ->
            bindRepeatingKey(
                backspace,
                initialDelayMs = 200L,
                repeatIntervalMs = 35L
            ) {
                deleteLastChar()
            }
        }
    }

    private fun updateKeyboardDisplay() {
        // 1. Update letter/symbol keys using cached holders - no layout inflation or findViewById
        for (holder in cachedLetterKeys) {
            holder.view.text = if (isSymbolsMode) {
                holder.sym
            } else if (isShifted) {
                holder.upper
            } else {
                holder.letter
            }
        }

        // 2. Update Shift key label and state
        shiftKeyView?.let { shift ->
            shift.text = if (isSymbolsMode) {
                "_"
            } else if (isCapsLock) {
                "⇪"
            } else {
                "⇧"
            }

            val theme = currentTheme
            if (theme != null) {
                val isActive = isShifted && !isSymbolsMode
                shift.background = if (isActive) shiftActiveDrawable else shiftNormalDrawable
                shift.setTextColor(if (isActive) theme.bgColor else theme.textColor)
            }
        }

        // 3. Update Symbols key label and state
        symKeyView?.let { sym ->
            sym.text = if (isSymbolsMode) "ABC" else "?123"

            val theme = currentTheme
            if (theme != null) {
                val isActive = isSymbolsMode
                sym.background = if (isActive) symActiveDrawable else symNormalDrawable
                sym.setTextColor(if (isActive) theme.bgColor else theme.textColor)
            }
        }

        // 4. Update Ctrl key label and state
        ctrlKeyView?.let { ctrl ->
            ctrl.text = if (isCtrlActive) "[CTRL]" else "CTRL"
            val theme = currentTheme
            if (theme != null) {
                val isActive = isCtrlActive
                ctrl.background = if (isActive) ctrlActiveDrawable else ctrlNormalDrawable
                ctrl.setTextColor(if (isActive) theme.bgColor else theme.accentColor)
            }
        }
    }

    private fun appendChar(char: String) {
        onSendInput(char)
    }

    private fun deleteLastChar() {
        onSendBackspace()
    }

    fun applyTheme(theme: TerminalTheme) {
        currentTheme = theme
        val defaultBgColor = android.graphics.Color.argb(35, 255, 255, 255)
        val accessoryBgColor = android.graphics.Color.argb(65, 255, 255, 255)
        val textColor = theme.textColor
        val promptColor = theme.promptColor
        val accentColor = theme.accentColor
        val cornerRadius = 8f

        fun createRippleDrawable(bgColor: Int): Drawable {
            val normalDrawable = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(bgColor)
                this.cornerRadius = cornerRadius
            }
            val rippleColor = ColorStateList.valueOf(promptColor and 0x33FFFFFF)
            return RippleDrawable(rippleColor, normalDrawable, null)
        }

        // Pre-create Shift, Sym, and Ctrl active/normal drawables so toggling is instant
        shiftNormalDrawable = createRippleDrawable(defaultBgColor)
        shiftActiveDrawable = createRippleDrawable(promptColor)
        symNormalDrawable = createRippleDrawable(defaultBgColor)
        symActiveDrawable = createRippleDrawable(promptColor)
        ctrlNormalDrawable = createRippleDrawable(accessoryBgColor)
        ctrlActiveDrawable = createRippleDrawable(promptColor)

        val typeface = theme.resolveTypeface(rootView.context)
        val prefs = app.olauncher.data.Prefs(rootView.context)
        val darkness = prefs.terminalFontDarkness
        val shadowPct = prefs.terminalFontShadow
        val fontStyle = if (prefs.terminalFontBold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
        for (tv in allKeys) {
            tv.setTypeface(typeface, fontStyle)
            TerminalTheme.applyTextShadow(tv, shadowPct)
            val isAccessory = accessoryKeys.contains(tv)
            val isShiftKey = tv.id == R.id.key_shift
            val isSymKey = tv.id == R.id.key_sym
            val isCtrlKey = tv.id == R.id.key_ctrl

            val textCol = when {
                isShiftKey && isShifted -> theme.bgColor
                isSymKey && isSymbolsMode -> theme.bgColor
                isCtrlKey && isCtrlActive -> theme.bgColor
                tv.id == R.id.key_enter || tv.id == R.id.key_apps -> promptColor
                isCtrlKey -> accentColor
                isAccessory -> accentColor
                else -> textColor
            }
            val finalCol = if ((isShiftKey && isShifted) || (isSymKey && isSymbolsMode) || (isCtrlKey && isCtrlActive)) {
                textCol
            } else {
                TerminalTheme.applyFontDarkness(textCol, darkness)
            }
            tv.setTextColor(finalCol)

            tv.background = when {
                isShiftKey -> if (isShifted) shiftActiveDrawable else shiftNormalDrawable
                isSymKey -> if (isSymbolsMode) symActiveDrawable else symNormalDrawable
                isCtrlKey -> if (isCtrlActive) ctrlActiveDrawable else ctrlNormalDrawable
                isAccessory -> createRippleDrawable(accessoryBgColor)
                else -> createRippleDrawable(defaultBgColor)
            }
        }

        rootView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
    }

    fun setGameArrowGlow(active: Boolean) {
        val theme = currentTheme ?: TerminalTheme.resolve(app.olauncher.data.Prefs(rootView.context))
        if (!active) {
            applyTheme(theme)
            return
        }
        val glowColor = theme.promptColor
        val fillColor = androidx.core.graphics.ColorUtils.setAlphaComponent(glowColor, 95)
        val strokePx = (2f * rootView.resources.displayMetrics.density).toInt().coerceAtLeast(2)
        val arrowIds = intArrayOf(R.id.key_left, R.id.key_down, R.id.key_up, R.id.key_right)
        for (id in arrowIds) {
            val tv = rootView.findViewById<TextView>(id) ?: continue
            val normalDrawable = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(fillColor)
                setStroke(strokePx, glowColor)
                cornerRadius = 10f
            }
            val rippleColor = ColorStateList.valueOf(glowColor and 0x55FFFFFF)
            tv.background = RippleDrawable(rippleColor, normalDrawable, null)
            tv.setTextColor(glowColor)
            tv.setShadowLayer(14f, 0f, 0f, glowColor)
        }
    }

    private fun animateKeycapTrigger(tv: TextView) {
        playKeycapPopSound()
        val theme = currentTheme ?: TerminalTheme.resolve(app.olauncher.data.Prefs(rootView.context))
        val origBg = tv.background
        val origTextColor = tv.currentTextColor
        val prefs = app.olauncher.data.Prefs(rootView.context)
        val shadowPct = prefs.terminalFontShadow
        val strokePx = (2f * rootView.resources.displayMetrics.density).toInt().coerceAtLeast(2)
        val evaluator = android.animation.ArgbEvaluator()

        val animBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f
        }
        tv.background = animBg

        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 480L
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                val colorBlend = if (f < 0.5f) {
                    evaluator.evaluate(f * 2f, theme.promptColor, theme.accentColor) as Int
                } else {
                    evaluator.evaluate((f - 0.5f) * 2f, theme.accentColor, theme.errorColor) as Int
                }
                val alpha = ((1f - f) * 220f).toInt().coerceIn(0, 220)
                animBg.setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(colorBlend, alpha))
                animBg.setStroke(strokePx, androidx.core.graphics.ColorUtils.setAlphaComponent(colorBlend, (alpha + 35).coerceAtMost(255)))
                tv.setTextColor(if (f < 0.45f) theme.bgColor else colorBlend)
                tv.setShadowLayer(14f * (1f - f), 0f, 0f, colorBlend)
                val s = 1f + 0.16f * kotlin.math.sin(f * Math.PI).toFloat()
                tv.scaleX = s
                tv.scaleY = s
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    tv.background = origBg
                    tv.setTextColor(origTextColor)
                    tv.scaleX = 1f
                    tv.scaleY = 1f
                    TerminalTheme.applyTextShadow(tv, shadowPct)
                }
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    onAnimationEnd(animation)
                }
            })
            start()
        }
    }

    private val keycapPopPcm: ShortArray by lazy {
        val sampleRate = 22050
        val count = (sampleRate * 0.032).toInt()
        val buf = ShortArray(count)
        var phaseBody = 0.0
        var phaseClick = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / count
            // iOS-style tactile pop: tight percussive transient + warm rounded resonant pop
            val bodyFreq = 460.0 + 360.0 * kotlin.math.sqrt(t)
            val clickFreq = 1350.0 - 550.0 * t
            phaseBody += 2.0 * Math.PI * bodyFreq / sampleRate
            phaseClick += 2.0 * Math.PI * clickFreq / sampleRate
            val attack = (i / 18.0).coerceAtMost(1.0)
            val bodyEnv = attack * kotlin.math.exp(-t * 6.5)
            val clickEnv = attack * kotlin.math.exp(-t * 16.0)
            val sample = (kotlin.math.sin(phaseBody) * bodyEnv * 0.72) + (kotlin.math.sin(phaseClick) * clickEnv * 0.28)
            buf[i] = (sample * 17000.0).toInt().coerceIn(-32767, 32767).toShort()
        }
        buf
    }

    private fun playKeycapPopSound() {
        val ctx = rootView.context
        if (app.olauncher.data.Prefs(ctx).terminalMuted) return
        val am = ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
        if (am != null && am.ringerMode != android.media.AudioManager.RINGER_MODE_NORMAL) return
        val pcm = keycapPopPcm
        Thread {
            try {
                val attrs = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val fmt = android.media.AudioFormat.Builder()
                    .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(22050)
                    .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val track = android.media.AudioTrack(
                    attrs,
                    fmt,
                    pcm.size * 2,
                    android.media.AudioTrack.MODE_STATIC,
                    android.media.AudioManager.AUDIO_SESSION_ID_GENERATE
                )
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(100)
                track.stop()
                track.release()
            } catch (_: Exception) {}
        }.start()
    }
}
