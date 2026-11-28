package dev.glasskeys

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.icu.text.BreakIterator
import android.inputmethodservice.InputMethodService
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
    private enum class Tone { KEY, AUX, PILL, ACTIVE, SHIFT, FLAT }

    private lateinit var board: LinearLayout
    private var page = Page.ABC
    private var shifted = false
    private var locked = false
    private var lastShift = 0L
    private var category = 0
    private var haptics = true
    private var sounds = false
    private var barOn = true
    private var popup: PopupWindow? = null
    private var voice: Pair<String, InputMethodSubtype>? = null

    private var barCells = arrayOfNulls<TextView>(3)
    private var barCommit = arrayOf("", "", "")

    private val accents = mapOf(
        'a' to "à á â ä æ ã å", 'c' to "ç č", 'e' to "è é ê ë ē",
        'i' to "ì í î ï", 'n' to "ñ ń", 'o' to "ò ó ô ö œ õ ø",
        's' to "ß š", 'u' to "ù ú û ü", 'y' to "ý ÿ", 'z' to "ž ź"
    )
    private val emoji = listOf(
        "Faces" to "😀 😃 😄 😁 😆 😅 😂 🤣 😊 😇 🙂 🙃 😉 😍 🥰 😎",
        "Hands" to "👍 👎 👋 🤚 ✋ 👌 ✌️ 🤞 🤟 🤘 👏 🙌 🫶 🙏 💪 👍🏽",
        "Life"  to "🐶 🐱 🦊 🐼 🌻 🌈 ☀️ 🌙 🍎 🍕 ☕ 🎂 ⚽ 🎮 🎵 🚀",
        "Love"  to "❤️ 🧡 💛 💚 💙 💜 🖤 🤍 💕 💯 ⭐ ✨ 🎉 🔥 ✅ 🌍"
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
        "family mom dad love like great awesome amazing happy sad tired hungry busy free ready late " +
        "early soon later again always never sometimes really very much more many little big small " +
        "long short high low right left next last before during while where why whatever whenever " +
        "should shall might must need needs needed going gonna wanna coming called calling call " +
        "message text email phone number address name meeting meet lunch dinner breakfast coffee " +
        "food water movie music song game play playing played watch watching read reading write " +
        "writing wrote send sent sending receive received tell told talk talking speak said says " +
        "feel feeling felt hope hoping wish wishing believe understand remember forget forgot " +
        "keep kept bring brought find found try trying tried start started stop stopped help helped " +
        "figma figment figure figured file files find finally fine fight " +
        "about above across actually already although another anyone anything around away " +
        "because become been being below between both bring can't couldn't didn't doesn't don't " +
        "enough everyone everything exactly better best perfect possible probably problem question " +
        "answer idea plan project work working worked job money pay paid cost price buy bought " +
        "app apple android keyboard phone photo picture video link page online"
    ).split(" ").distinct()

    private val handler = Handler(Looper.getMainLooper())
    private var holdingDelete = false
    private val repeatDelete = object : Runnable {
        override fun run() {
            if (!holdingDelete) return
            eraseOne()
            handler.postDelayed(this, 65L)
        }
    }

    private fun stopRepeat() {
        holdingDelete = false
        handler.removeCallbacks(repeatDelete)
    }
    private fun cleanUpTouches() { stopRepeat(); popup?.dismiss() }
    private fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()
    private val landscape get() =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private fun manager() = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager

    override fun onEvaluateFullscreenMode() = false

    override fun onCreateInputView(): View {
        cleanUpTouches()
        board = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(dp(3), dp(6), dp(3), dp(2))
            if (Build.VERSION.SDK_INT >= 30) {
                setOnApplyWindowInsetsListener { v, w ->
                    val n = w.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout())
                    v.setPadding(dp(3) + n.left, dp(6), dp(3) + n.right, dp(2) + n.bottom)
                    w
                }
            }
        }
        render()
        return board
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (!restarting) {
            page = when (info.inputType and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE,
                InputType.TYPE_CLASS_DATETIME -> Page.NUM
                else -> Page.ABC
            }
            locked = false; category = 0
        }
        lastShift = 0L
        if (!locked) shifted = wantsCaps()
        val prefs = getSharedPreferences("options", MODE_PRIVATE)
        haptics = prefs.getBoolean("haptics", true)
        sounds = prefs.getBoolean("sounds", false)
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
        refreshBar()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        cleanUpTouches()
        super.onFinishInputView(finishingInput)
    }
    override fun onWindowHidden() { cleanUpTouches(); super.onWindowHidden() }
    override fun onDestroy() { cleanUpTouches(); super.onDestroy() }

    private fun gradient(top: Int, bottom: Int, radius: Int) =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(getColor(top), getColor(bottom))).apply {
            cornerRadius = dp(radius).toFloat()
        }

    private fun row(height: Int = if (landscape) 38 else 50): LinearLayout {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            gravity = Gravity.CENTER_VERTICAL
        }
        board.addView(r, -1, dp(height))
        return r
    }

    private fun gap(row: LinearLayout, weight: Float) {
        row.addView(Space(this), LinearLayout.LayoutParams(0, 1, weight))
    }

    private fun key(
        row: LinearLayout, label: String, weight: Float = 1f, tone: Tone = Tone.KEY,
        icon: Int = 0, sp: Float = 22f, say: String = label, press: () -> Unit
    ): View {
        val ink = when (tone) {
            Tone.ACTIVE -> Color.WHITE
            Tone.SHIFT -> getColor(R.color.ink_dark)
            else -> getColor(R.color.ink)
        }
        val v: View = if (icon != 0) ImageView(this).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(ink)
            scaleType = ImageView.ScaleType.CENTER
        } else TextView(this).apply {
            text = label; textSize = sp; setTextColor(ink)
            gravity = Gravity.CENTER; includeFontPadding = false
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }

        val ripple = ColorStateList.valueOf(0x40FFFFFF)
        v.background = if (tone == Tone.FLAT) {
            RippleDrawable(ripple, null, GradientDrawable().apply {
                setColor(Color.WHITE); cornerRadius = dp(100).toFloat()
            })
        } else {
            val fill = when (tone) {
                Tone.ACTIVE -> R.color.go_hi
                Tone.SHIFT -> R.color.shift_on
                Tone.PILL -> R.color.pill
                Tone.AUX -> R.color.aux
                else -> R.color.face
            }
            val radius = if (tone == Tone.PILL || tone == Tone.ACTIVE) 100 else 8
            val face = GradientDrawable().apply {
                setColor(getColor(fill)); cornerRadius = dp(radius).toFloat()
            }
            RippleDrawable(ripple, face, null)
        }
        v.elevation = 0f
        v.isFocusable = true
        v.isSoundEffectsEnabled = sounds
        v.isHapticFeedbackEnabled = haptics
        v.contentDescription = say
        v.setOnClickListener {
            if (haptics) it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            press()
        }
        val vm = if (landscape) 3 else 5
        row.addView(v, LinearLayout.LayoutParams(0, -1, weight).apply {
            setMargins(dp(3), dp(vm), dp(3), dp(vm))
        })
        return v
    }

    private fun render() {
        if (!::board.isInitialized) return
        cleanUpTouches()
        board.removeAllViews()
        barCells = arrayOfNulls(3)
        board.background = gradient(R.color.sheet_hi, R.color.sheet_lo, 0)
        if (page == Page.ABC && barOn) suggestionBar()
        when (page) {
            Page.ABC -> letters()
            Page.NUM, Page.SYM -> symbols()
            Page.EMOJI -> emojis()
        }
        if (page != Page.EMOJI) bottom()
        footer()
    }

    private fun go(p: Page) {
        lastShift = 0L; page = p
        if (p == Page.ABC && !locked) shifted = wantsCaps()
        render()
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
        lastShift = 0L
        syncCaps()
        refreshBar()
    }

    // ---------- key pages ----------

    private fun letters() {
        fun add(r: LinearLayout, chars: String) {
            for (c in chars) {
                val s = if (shifted || locked) c.uppercaseChar().toString() else c.toString()
                val v = key(r, s) { write(s) }
                accents[c]?.let { variants ->
                    v.setOnLongClickListener { showAccents(it, variants); true }
                }
            }
        }
        add(row(), "qwertyuiop")
        val middle = row()
        gap(middle, 0.5f); add(middle, "asdfghjkl"); gap(middle, 0.5f)
        val r = row()
        key(r, "Shift", 1.5f, if (shifted || locked) Tone.SHIFT else Tone.AUX,
            if (locked) R.drawable.ic_lock else R.drawable.ic_shift,
            say = if (locked) "Caps lock on" else if (shifted) "Shift on" else "Shift") {
            val now = SystemClock.uptimeMillis()
            when {
                locked -> { locked = false; shifted = false; lastShift = 0L }
                lastShift != 0L && now - lastShift <= ViewConfiguration.getDoubleTapTimeout() -> {
                    locked = true; shifted = true; lastShift = 0L
                }
                else -> { shifted = !shifted; lastShift = now }
            }
            render()
        }
        add(r, "zxcvbnm"); deleteKey(r, 1.5f)
    }

    private fun symbols() {
        val more = page == Page.SYM
        val top = if (more) "[]{}#%^*+=" else "1234567890"
        val mid = if (more) "_\\|~<>€£¥•" else "-/:;()\$&@\""
        for (chars in listOf(top, mid)) {
            val r = row()
            for (c in chars) key(r, c.toString()) { write(c.toString()) }
        }
        val r = row()
        key(r, if (more) "123" else "#+=", 1.5f, Tone.AUX, sp = 16f) {
            go(if (more) Page.NUM else Page.SYM)
        }
        for (c in ".,?!'") key(r, c.toString()) { write(c.toString()) }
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
                key(r, extra) { write(extra) }; key(r, ".") { write(".") }
            }
        }
        key(r, "space", 5f, Tone.PILL, sp = 16f, say = "Space") { write(" ") }
        enterKey(r, 2.5f)
    }

    private fun emojis() {
        val tabs = row()
        emoji.forEachIndexed { i, group ->
            key(tabs, group.first, tone = if (i == category) Tone.SHIFT else Tone.AUX,
                sp = 15f) { category = i; render() }
        }
        for (cells in emoji[category].second.split(" ").chunked(8)) {
            val r = row()
            for (s in cells) key(r, s, sp = 24f) { write(s) }
        }
        val r = row()
        key(r, "ABC", 1.5f, Tone.PILL, sp = 16f) { go(Page.ABC) }
        key(r, "space", 4f, Tone.PILL, sp = 16f, say = "Space") { write(" ") }
        deleteKey(r, 1.5f); enterKey(r, 2f)
    }

    private fun footer() {
        val r = row(if (landscape) 30 else 40)
        gap(r, 0.3f)
        key(r, "Choose keyboard", 1.2f, Tone.FLAT, R.drawable.ic_globe) {
            manager().showInputMethodPicker()
        }
        gap(r, 7f)
        val target = voice
        if (Build.VERSION.SDK_INT >= 28 && target != null) {
            key(r, "Use voice keyboard", 1.2f, Tone.FLAT, R.drawable.ic_mic) {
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
        val items = variants.split(" ").map {
            if (shifted || locked) it.uppercase(Locale.ROOT) else it
        }
        val bar = LinearLayout(this)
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

    private fun wantsCaps(): Boolean {
        val t = currentInputEditorInfo?.inputType ?: return false
        if ((t and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false
        return (currentInputConnection?.getCursorCapsMode(t) ?: 0) != 0
    }

    private fun syncCaps() {
        if (page != Page.ABC || locked) return
        val next = wantsCaps()
        if (shifted != next) { shifted = next; render() }
    }

    private fun write(s: String) {
        val ic = currentInputConnection ?: return
        lastShift = 0L
        if (ic.commitText(s, 1)) { syncCaps(); refreshBar() }
    }

    private fun eraseOne() {
        val ic = currentInputConnection ?: return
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
        val v = key(r, "Backspace", weight, Tone.AUX, R.drawable.ic_delete) {
            eraseOne(); syncCaps(); refreshBar()
        }
        v.setOnLongClickListener {
            stopRepeat(); holdingDelete = true; repeatDelete.run(); true
        }
        v.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP ||
                e.actionMasked == MotionEvent.ACTION_CANCEL) stopRepeat()
            false
        }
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
        }
    }
}
