package dev.glasskeys

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.*

class SetupActivity : Activity() {
    private fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("options", MODE_PRIVATE)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(26), dp(22), dp(24))
            isFocusableInTouchMode = true
        }
        val scroll = ScrollView(this).apply { addView(box); isFillViewport = true }
        if (Build.VERSION.SDK_INT >= 35) {
            scroll.setOnApplyWindowInsetsListener { v, w ->
                val b = w.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
                w
            }
        }
        setContentView(scroll)

        fun label(s: String, sp: Float) {
            box.addView(TextView(this).apply {
                text = s; textSize = sp; setPadding(0, dp(6), 0, dp(10))
            })
        }
        fun button(s: String, action: () -> Unit) {
            box.addView(Button(this).apply {
                text = s; isAllCaps = false; setOnClickListener { action() }
            })
        }
        fun setting(s: String, key: String, default: Boolean) {
            box.addView(CheckBox(this).apply {
                text = s
                isChecked = prefs.getBoolean(key, default)
                setOnCheckedChangeListener { _, yes -> prefs.edit().putBoolean(key, yes).apply() }
            })
        }

        label("GlassKeys", 30f)
        label("Enable GlassKeys in Android settings, then select it as your keyboard.", 17f)
        button("1. Enable keyboard") {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        button("2. Choose keyboard") {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }
        setting("Key haptics", "haptics", true)
        setting("Key sounds", "sounds", false)
        setting("Key preview bubbles", "preview", true)
        setting("Double-space types a period", "dspace", true)
        if (Build.VERSION.SDK_INT >= 31) {
            setting("Frosted blur behind keyboard (experimental)", "blur", false)
        }
        label("Try it here", 20f)
        box.addView(EditText(this).apply {
            hint = "Type a sentence or try an emoji…"
            minLines = 3
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        })
        label("GlassKeys stores these settings and your 24 most recent emoji on this device. It never stores what you type.", 14f)
    }
}
