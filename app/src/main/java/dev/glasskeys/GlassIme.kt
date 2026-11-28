package dev.glasskeys

import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.icu.text.BreakIterator
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import android.widget.*
import java.util.Locale

class GlassIme : InputMethodService() {
    private enum class Page { ABC, NUM, SYM, EMOJI }

    private lateinit var root: FrameLayout
    private lateinit var board: LinearLayout
    private lateinit var bubble: BubbleView

    private val queue = KeyQueue()
    private val letterKeys = ArrayList<Pair<GlassKeyView, Char>>()
    private var shiftKey: GlassKeyView? = null
    private var bubbleOwner: GlassKeyView? = null

    private var page = Page.ABC
    private var shifted = false
    private var locked = false
    private var lastShift = 0L
    private var lastSpace = 0L
    private var category = 1
    private var haptics = true
    private var sounds = false
    private var previewOn = true
    private var doubleSpace = true
    private var blurOn = false
    private var barOn = true
    private var popup: PopupWindow? = null
    private var voice: Pair<String, InputMethodSubtype>? = null

    private var barCells = arrayOfNulls<TextView>(3)
    private var barCommit = arrayOf("", "", "")

    private val glyphPaint = Paint()
    private val emojiCache = HashMap<Int, List<String>>()
    private val audio by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }

    private val accents = mapOf(
        'a' to "à á â ä æ ã å", 'c' to "ç č", 'e' to "è é ê ë ē",
        'i' to "ì í î ï", 'n' to "ñ ń", 'o' to "ò ó ô ö œ õ ø",
        's' to "ß š", 'u' to "ù ú û ü", 'y' to "ý ÿ", 'z' to "ž ź"
    )

    // Small built-in word list (most common first). Nothing is learned or stored.
    private val words = (
        "the be to of and a in that have it for not on with he as you do at this but his by from " +
        "they we say her she or an will my one all would there their what so up out if about who " +
        "get which go me when make can like time no just him know take people into year your good " +
        "some could them see other than then now look only come its over think also back after use " +
        "two how our work first well way even new want because any these give day most us " +
        "hello hey hi thanks thank please sorry yes yeah okay ok sure maybe today tomorrow tonight " +
        "yesterday morning evening night week weekend home house office school class friend friends " +
        "family mom dad love great awesome amazing happy sad tired hungry busy free ready late " +
        "early soon later again always never sometimes really very much more many little big small " +
        "long short high low right left next last before during while where why whatever whenever " +
        "should shall might must need needs needed going gonna wanna coming called calling call " +
        "message text email phone number address name meeting meet lunch dinner breakfast coffee " +
        "food water movie music song game play playing played watch watching read reading write " +
        "writing wrote send sent sending receive received tell told talk talking speak said says " +
        "feel feeling felt hope hoping wish wishing believe understand remember forget forgot " +
        "keep kept bring brought find found try trying tried start started stop stopped help helped " +
        "figma figment figure figured file files finally fine fight " +
        "about above across actually already although another anyone anything around away " +
        "become been being below between both can't couldn't didn't doesn't don't " +
        "enough everyone everything exactly better best perfect possible probably problem question " +
        "answer idea plan project working worked job money pay paid cost price buy bought " +
        "app apple android keyboard photo picture video link page online"
    ).split(" ").distinct()

    private val handler = Handler(Looper.getMainLooper())
    private val barRefresh = Runnable { syncCaps(); refreshBar() }

    private fun scheduleBar() {
        handler.removeCallbacks(barRefresh)
        handler.postDelayed(barRefresh, 30L)
    }

    private fun cleanUpTouches() {
        popup?.dismiss()
        if (::bubble.isInitialized) bubble.hide()
        bubbleOwner = null
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()
    private val landscape get() =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private fun manager() = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
    private fun prefs() = getSharedPreferences("options", MODE_PRIVATE)

    override fun onEvaluateFullscreenMode() = false

    override fun onCreateInputView(): View {
        cleanUpTouches()
        board = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            isMotionEventSplittingEnabled = true
            setPadding(dp(3), dp(6), dp(3), dp(2))
            if (Build.VERSION.SDK_INT >= 30) {
                setOnApplyWindowInsetsListener { v, w ->
                    val n = w.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout())
                    v.setPadding(dp(3) + n.left, dp(6), dp(3) + n.right, dp(2) + n.bottom)
                    w
                }
            }
        }
        bubble = BubbleView(this)
        root = FrameLayout(this).apply {
            isMotionEventSplittingEnabled = true
            addView(board, FrameLayout.LayoutParams(-1, -2))
            addView(bubble, FrameLayout.LayoutParams(-1, -1))
        }
        render()
        return root
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (!restarting) {
            page = when (info.inputType and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE,
                InputType.TYPE_CLASS_DATETIME -> Page.NUM
                else -> Page.ABC
            }
            locked = false; category = 1
        }
        lastShift = 0L; lastSpace = 0L
        if (!locked) shifted = wantsCaps()
        val p = prefs()
        haptics = p.getBoolean("haptics", true)
        sounds = p.getBoolean("sounds", false)
        previewOn = p.getBoolean("preview", true)
        doubleSpace = p.getBoolean("dspace", true)
        blurOn = setBlur(p.getBoolean("blur", false))
        voice = findVoice(info.inputType)
        barOn = suggestionsAllowed(info.inputType)
        render()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd,
            candidatesStart, candidatesEnd)
        scheduleBar()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        cleanUpTouches()
        super.onFinishInputView(finishingInput)
    }
    override fun onWindowHidden() { cleanUpTouches(); super.onWindowHidden() }
    override fun onDestroy() {
        cleanUpTouches()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /** Experimental: asks Android 12+ to blur what is behind the keyboard window. Falls back silently. */
    private fun setBlur(on: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        return try {
            val w = window?.window
            val wm = getSystemService(WindowManager::class.java)
            if (w != null && on && wm.isCrossWindowBlurEnabled) {
                w.setBackgroundBlurRadius(dp(36))
                true
            } else {
                w?.setBackgroundBlurRadius(0)
                false
            }
        } catch (t: Throwable) {
            false
        }
    }

    private fun gradient(top: Int, bottom: Int, radius: Int) =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(getColor(top), getColor(bottom))).apply {
            cornerRadius = dp(radius).toFloat()
        }

    private fun row(height: Int = if (landscape) 38 else 50): LinearLayout {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            isMotionEventSplittingEnabled = true
            gravity = Gravity.CENTER_VERTICAL
        }
        board.addView(r, -1, dp(height))
        return r
    }

    private fun gap(row: LinearLayout, weight: Float) {
        row.addView(Space(this), LinearLayout.LayoutParams(0, 1, weight))
    }

    // ---------- key factory and press feedback ----------

    private fun key(
        row: LinearLayout, label: String, weight: Float = 1f, tone: Tone = Tone.KEY,
        icon: Int = 0, sp: Float = 22f, say: String = label, preview: Boolean = false,
        deferred: Boolean = false, scrollable: Boolean = false, inset: Int = -1,
        press: (() -> Unit)? = null
    ): GlassKeyView {
        val v = GlassKeyView(this)
        v.tone = tone
        if (icon != 0) v.icon = getDrawable(icon) else v.label = label
        v.textSp = sp
        v.insetX = dp(if (inset >= 0) inset else 3).toFloat()
        v.insetY = dp(if (inset >= 0) inset else if (landscape) 3 else 5).toFloat()
        v.preview = preview
        v.deferred = deferred
        v.scrollable = scrollable
        v.queue = queue
        v.action = press
        v.contentDescription = say
        v.onDown = { k -> feedback(k) }
        v.onUp = { k -> hidePreview(k) }
        row.addView(v, LinearLayout.LayoutParams(0, -1, weight))
        return v
    }

    private fun feedback(k: GlassKeyView) {
        if (haptics) k.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (sounds) audio.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD)
        if (previewOn && k.preview && k.label.isNotEmpty()) showPreview(k)
    }

    private fun showPreview(k: GlassKeyView) {
        val a = IntArray(2)
        val b = IntArray(2)
        k.getLocationInWindow(a)
        bubble.getLocationInWindow(b)
        val l = (a[0] - b[0]).toFloat()
        val t = (a[1] - b[1]).toFloat()
        bubble.show(k.label, l + k.insetX, t + k.insetY,
            l + k.width - k.insetX, t + k.height - k.insetY)
        bubbleOwner = k
    }

    private fun hidePreview(k: GlassKeyView) {
        if (bubbleOwner === k) {
            bubble.hide()
            bubbleOwner = null
        }
    }

    private fun render() {
        if (!::board.isInitialized) return
        cleanUpTouches()
        board.removeAllViews()
        letterKeys.clear()
        shiftKey = null
        barCells = arrayOfNulls(3)
        board.background = BackdropDrawable().apply { alpha = if (blurOn) 200 else 255 }
        if (page == Page.ABC && barOn) suggestionBar()
        when (page) {
            Page.ABC -> letters()
            Page.NUM, Page.SYM -> symbols()
            Page.EMOJI -> emojis()
        }
        if (page != Page.EMOJI) bottom()
        footer()
    }

    // Page changes rebuild the views, so they run after the current touch has finished.
    private fun go(p: Page) {
        handler.post {
            lastShift = 0L; lastSpace = 0L; page = p
            if (p == Page.ABC && !locked) shifted = wantsCaps()
            render()
        }
    }

    // ---------- suggestion bar ----------

    private fun suggestionsAllowed(t: Int): Boolean {
        if ((t and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false
        if ((t and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0) return false
        return (t and InputType.TYPE_MASK_VARIATION) !in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI
        )
    }

    private fun suggestionBar() {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(3), dp(4), dp(3))
            background = GradientDrawable().apply {
                setColor(getColor(R.color.bar)); cornerRadius = dp(100).toFloat()
            }
        }
        board.addView(bar, LinearLayout.LayoutParams(-1, dp(if (landscape) 34 else 42)).apply {
            setMargins(dp(4), dp(2), dp(4), dp(5))
        })
        for (i in 0..2) {
            val cell = TextView(this).apply {
                textSize = 16f; setTextColor(getColor(R.color.ink))
                gravity = Gravity.CENTER; includeFontPadding = false
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8), 0, dp(8), 0)
                if (i == 1) background = GradientDrawable().apply {
                    setColor(getColor(R.color.bar_sel)); cornerRadius = dp(100).toFloat()
                }
                isFocusable = true
                setOnClickListener {
                    if (haptics) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    pick(i)
                }
            }
            barCells[i] = cell
            bar.addView(cell, LinearLayout.LayoutParams(0, -1, 1f))
        }
        refreshBar()
    }

    private fun currentWord(): String {
        val ic = currentInputConnection ?: return ""
        // Read transiently; never stored or logged.
        val before = ic.getTextBeforeCursor(32, 0)?.toString() ?: return ""
        var i = before.length
        while (i > 0 && (before[i - 1].isLetter() || before[i - 1] == '\'')) i--
        return before.substring(i)
    }

    private fun cased(s: String, typed: String): String = when {
        typed.length > 1 && typed.all { it.isUpperCase() } -> s.uppercase(Locale.ROOT)
        typed.isNotEmpty() && typed.first().isUpperCase() ->
            s.replaceFirstChar { it.uppercaseChar() }
        else -> s
    }

    private fun refreshBar() {
        if (barCells[0] == null) return
        val w = currentWord()
        val commit = arrayOf("", "", "")
        val show = arrayOf("", "", "")
        if (w.isEmpty()) {
            commit[0] = "I"; commit[1] = "The"; commit[2] = "I'm"
            for (i in 0..2) show[i] = commit[i]
        } else {
            val low = w.lowercase(Locale.ROOT)
            val hits = words.filter { it.startsWith(low) && it != low }.take(2)
                .map { cased(it, w) }
            commit[0] = w; show[0] = "\u201C$w\u201D"
            for (i in hits.indices) { commit[i + 1] = hits[i]; show[i + 1] = hits[i] }
        }
        barCommit = commit
        for (i in 0..2) barCells[i]?.text = show[i]
    }

    private fun pick(i: Int) {
        val s = barCommit[i]
        if (s.isEmpty()) return
        val ic = currentInputConnection ?: return
        val w = currentWord()
        ic.beginBatchEdit()
        if (w.isNotEmpty()) ic.deleteSurroundingText(w.length, 0)
        ic.commitText("$s ", 1)
        ic.endBatchEdit()
        lastShift = 0L; lastSpace = 0L
        syncCaps()
        refreshBar()
    }

    // ---------- key pages ----------

    /** Updates letter labels and the shift key in place, so a rolling fast typist's fingers are never cancelled. */
    private fun applyCase() {
        val up = shifted || locked
        for ((v, c) in letterKeys) {
            v.label = if (up) c.uppercaseChar().toString() else c.toString()
        }
        shiftKey?.let {
            it.tone = if (up) Tone.SHIFT else Tone.AUX
            it.icon = getDrawable(if (locked) R.drawable.ic_lock else R.drawable.ic_shift)
            it.contentDescription =
                if (locked) "Caps lock on" else if (shifted) "Shift on" else "Shift"
        }
    }

    private fun letters() {
        fun add(r: LinearLayout, chars: String) {
            val up = shifted || locked
            for (c in chars) {
                val v = key(r, if (up) c.uppercaseChar().toString() else c.toString(),
                    preview = true, deferred = accents.containsKey(c))
                v.action = { write(v.label) }
                accents[c]?.let { variants ->
                    v.longPress = { showAccents(v, variants); true }
                }
                letterKeys.add(v to c)
            }
        }
        add(row(), "qwertyuiop")
        val middle = row()
        gap(middle, 0.5f); add(middle, "asdfghjkl"); gap(middle, 0.5f)
        val r = row()
        val sk = key(r, "Shift", 1.5f, Tone.AUX, R.drawable.ic_shift, say = "Shift")
        sk.action = {
            val now = SystemClock.uptimeMillis()
            when {
                locked -> { locked = false; shifted = false; lastShift = 0L }
                lastShift != 0L && now - lastShift <= ViewConfiguration.getDoubleTapTimeout() -> {
                    locked = true; shifted = true; lastShift = 0L
                }
                else -> { shifted = !shifted; lastShift = now }
            }
            applyCase()
        }
        shiftKey = sk
        add(r, "zxcvbnm")
        deleteKey(r, 1.5f)
        applyCase()
    }

    private fun symbols() {
        val more = page == Page.SYM
        val top = if (more) "[]{}#%^*+=" else "1234567890"
        val mid = if (more) "_\\|~<>€£¥•" else "-/:;()\$&@\""
        for (chars in listOf(top, mid)) {
            val r = row()
            for (c in chars) key(r, c.toString(), preview = true) { write(c.toString()) }
        }
        val r = row()
        key(r, if (more) "123" else "#+=", 1.5f, Tone.AUX, sp = 16f) {
            go(if (more) Page.NUM else Page.SYM)
        }
        for (c in ".,?!'") key(r, c.toString(), preview = true) { write(c.toString()) }
        deleteKey(r, 1.5f)
    }

    private fun bottom() {
        val r = row()
        key(r, if (page == Page.ABC) "123" else "ABC", 1.25f, Tone.PILL, sp = 16f) {
            go(if (page == Page.ABC) Page.NUM else Page.ABC)
        }
        key(r, "Emoji", 1.25f, Tone.PILL, R.drawable.ic_smile) { go(Page.EMOJI) }
        val t = currentInputEditorInfo?.inputType ?: 0
        if (page == Page.ABC && (t and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT) {
            val extra = when (t and InputType.TYPE_MASK_VARIATION) {
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> "@"
                InputType.TYPE_TEXT_VARIATION_URI -> "/"
                else -> null
            }
            if (extra != null) {
                key(r, extra, preview = true) { write(extra) }
                key(r, ".", preview = true) { write(".") }
            }
        }
        key(r, "space", 5f, Tone.PILL, sp = 16f, say = "Space") { write(" ") }
        enterKey(r, 2.5f)
    }

    // ---------- emoji ----------

    private fun emojiFor(i: Int): List<String> {
        if (i == 0) return recents()
        return emojiCache.getOrPut(i) {
            Emoji.groups[i].third.split(" ").filter { it.isNotEmpty() && glyphPaint.hasGlyph(it) }
        }
    }

    private fun recents(): List<String> =
        (prefs().getString("recent", "") ?: "").split(" ").filter { it.isNotEmpty() }

    private fun addRecent(s: String) {
        val list = ArrayList(recents())
        list.remove(s)
        list.add(0, s)
        prefs().edit().putString("recent", list.take(24).joinToString(" ")).apply()
    }

    private fun emojis() {
        val tabs = row(if (landscape) 32 else 42)
        Emoji.groups.forEachIndexed { i, g ->
            val icon = if (glyphPaint.hasGlyph(g.second)) g.second else g.first.take(1)
            key(tabs, icon, tone = if (i == category) Tone.PILL else Tone.FLAT,
                sp = 18f, say = g.first, inset = 2) {
                handler.post { category = i; render() }
            }
        }
        val list = emojiFor(category)
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isMotionEventSplittingEnabled = true
        }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (list.isEmpty()) {
            grid.addView(TextView(this).apply {
                text = "Emoji you use will appear here"
                setTextColor(getColor(R.color.ink)); alpha = 0.6f
                gravity = Gravity.CENTER; textSize = 14f
            }, LinearLayout.LayoutParams(-1, dp(80)))
        }
        for (cells in list.chunked(8)) {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                isMotionEventSplittingEnabled = true
            }
            grid.addView(r, LinearLayout.LayoutParams(-1, dp(46)))
            for (s in cells) {
                key(r, s, tone = Tone.FLAT, sp = 26f, scrollable = true, inset = 1) {
                    addRecent(s); write(s)
                }
            }
            for (n in cells.size until 8) gap(r, 1f)
        }
        scroll.addView(grid, ViewGroup.LayoutParams(-1, -2))
        board.addView(scroll, LinearLayout.LayoutParams(-1, dp(if (landscape) 96 else 156)))

        val r = row()
        key(r, "ABC", 1.5f, Tone.PILL, sp = 16f) { go(Page.ABC) }
        key(r, "space", 4f, Tone.PILL, sp = 16f, say = "Space") { write(" ") }
        deleteKey(r, 1.5f)
        enterKey(r, 2f)
    }

    private fun footer() {
        val r = row(if (landscape) 30 else 40)
        gap(r, 0.3f)
        key(r, "Choose keyboard", 1.2f, Tone.FLAT, R.drawable.ic_globe, inset = 2) {
            manager().showInputMethodPicker()
        }
        gap(r, 7f)
        val target = voice
        if (Build.VERSION.SDK_INT >= 28 && target != null) {
            key(r, "Use voice keyboard", 1.2f, Tone.FLAT, R.drawable.ic_mic, inset = 2) {
                switchInputMethod(target.first, target.second)
            }
        } else {
            gap(r, 1.2f)
        }
        gap(r, 0.3f)
    }

    private fun findVoice(t: Int): Pair<String, InputMethodSubtype>? {
        if (Build.VERSION.SDK_INT < 28) return null
        val v = t and InputType.TYPE_MASK_VARIATION
        val sensitive = when (t and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER -> v == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            InputType.TYPE_CLASS_TEXT -> v in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
            else -> false
        }
        if (sensitive) return null
        val imm = manager()
        for (ime in imm.enabledInputMethodList) {
            for (sub in imm.getEnabledInputMethodSubtypeList(ime, true)) {
                if (sub.mode.equals("voice", ignoreCase = true)) return ime.id to sub
            }
        }
        return null
    }

    private fun showAccents(anchor: View, variants: String) {
        popup?.dismiss()
        bubble.hide()
        val items = variants.split(" ").map {
            if (shifted || locked) it.uppercase(Locale.ROOT) else it
        }
        val bar = LinearLayout(this).apply { isMotionEventSplittingEnabled = true }
        val width = minOf(dp(42) * items.size, board.width)
        val p = PopupWindow(bar, width, dp(50), false).apply {
            setBackgroundDrawable(gradient(R.color.sheet_hi, R.color.sheet_lo, 12))
            isOutsideTouchable = true
            elevation = dp(5).toFloat()
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        }
        for (s in items) key(bar, s, sp = 20f) { p.dismiss(); write(s) }
        popup = p
        p.setOnDismissListener { if (popup === p) popup = null }
        p.showAsDropDown(anchor, (anchor.width - width) / 2, -anchor.height - p.height)
    }

    // ---------- text output ----------

    private fun wantsCaps(): Boolean {
        val t = currentInputEditorInfo?.inputType ?: return false
        if ((t and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false
        return (currentInputConnection?.getCursorCapsMode(t) ?: 0) != 0
    }

    private fun syncCaps() {
        if (page != Page.ABC || locked) return
        val next = wantsCaps()
        if (shifted != next) { shifted = next; applyCase() }
    }

    private fun write(s: String) {
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        // Double-space becomes ". " after a word, like iOS.
        if (s == " " && doubleSpace && page == Page.ABC && lastSpace != 0L && now - lastSpace < 450L) {
            val before = ic.getTextBeforeCursor(2, 0)?.toString()
            if (before != null && before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
                ic.endBatchEdit()
                lastSpace = 0L
                afterCommit(". ")
                return
            }
        }
        lastSpace = if (s == " ") now else 0L
        lastShift = 0L
        if (ic.commitText(s, 1)) afterCommit(s)
    }

    // Avoids a round-trip to the app after plain letters; only punctuation/space can change auto-caps.
    private fun afterCommit(s: String) {
        if (page == Page.ABC) {
            if (s.length == 1 && s[0].isLetterOrDigit()) {
                if (shifted && !locked) { shifted = false; applyCase() }
            } else {
                syncCaps()
            }
        }
        scheduleBar()
    }

    private fun eraseOne() {
        val ic = currentInputConnection ?: return
        lastSpace = 0L
        if (!ic.getSelectedText(0).isNullOrEmpty()) {
            ic.commitText("", 1)
            return
        }
        // Delete a character cluster, not just half a surrogate pair.
        // Surrounding text is used transiently and is never stored or logged.
        val tail = ic.getTextBeforeCursor(128, 0)?.toString()
        if (!tail.isNullOrEmpty()) {
            val iter = BreakIterator.getCharacterInstance()
            iter.setText(tail)
            val start = iter.preceding(tail.length)
            if (start != BreakIterator.DONE &&
                ic.deleteSurroundingText(tail.length - start, 0)) return
        }
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    private fun deleteKey(r: LinearLayout, weight: Float) {
        val v = key(r, "Backspace", weight, Tone.AUX, R.drawable.ic_delete)
        v.action = { eraseOne(); scheduleBar() }
        v.repeating = true
    }

    private fun editorAction(): Pair<Int, String>? {
        val i = currentInputEditorInfo ?: return null
        if ((i.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return null
        val custom = i.actionLabel?.toString()
        if (i.actionId != 0 && !custom.isNullOrBlank()) return i.actionId to custom
        val a = i.imeOptions and EditorInfo.IME_MASK_ACTION
        val name = when (a) {
            EditorInfo.IME_ACTION_GO -> "Go"
            EditorInfo.IME_ACTION_SEARCH -> "Search"
            EditorInfo.IME_ACTION_SEND -> "Send"
            EditorInfo.IME_ACTION_NEXT -> "Next"
            EditorInfo.IME_ACTION_DONE -> "Done"
            EditorInfo.IME_ACTION_PREVIOUS -> "Prev"
            else -> return null
        }
        return a to name
    }

    private fun enterKey(r: LinearLayout, weight: Float) {
        val a = editorAction()
        key(r, a?.second ?: "return", weight, if (a == null) Tone.PILL else Tone.ACTIVE,
            sp = 16f) {
            val ic = currentInputConnection
            if (ic != null && (a == null || !ic.performEditorAction(a.first))) {
                val t = currentInputEditorInfo?.inputType ?: 0
                if ((t and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
                    (t and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) write("\n")
                else sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            }
            lastSpace = 0L
        }
    }
}
