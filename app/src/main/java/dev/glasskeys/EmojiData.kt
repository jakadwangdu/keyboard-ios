package dev.glasskeys

/**
 * Emoji are drawn by the device's own emoji font. At runtime GlassIme keeps only the entries
 * that this Android version can actually render (Paint.hasGlyph), so older phones never show
 * empty boxes and newer phones show everything their system font supports.
 * Each group is: name, tab icon, space-separated emoji.
 */
object Emoji {
    val groups: List<Triple<String, String, String>> = listOf(
        Triple("Recent", "🕘", ""),
        Triple(
            "Smileys", "😀",
            "😀 😃 😄 😁 😆 😅 🤣 😂 🙂 🙃 😉 😊 😇 🥰 😍 🤩 😘 😗 ☺️ 😚 😙 🥲 😋 😛 😜 🤪 😝 🤑 🤗 🤭 🤫 🤔 " +
                "🤐 🤨 😐 😑 😶 😏 😒 🙄 😬 🤥 😌 😔 😪 🤤 😴 😷 🤒 🤕 🤢 🤮 🤧 🥵 🥶 🥴 😵 🤯 🤠 🥳 😎 🤓 🧐 " +
                "😕 😟 🙁 ☹️ 😮 😯 😲 😳 🥺 😦 😧 😨 😰 😥 😢 😭 😱 😖 😣 😞 😓 😩 😫 🥱 😤 😡 😠 🤬 😈 👿 💀 " +
                "☠️ 💩 🤡 👹 👺 👻 👽 👾 🤖 🫠 🫡 🫢 🫣 🥹 🫥 🫨"
        ),
        Triple(
            "People", "👋",
            "👋 🤚 🖐️ ✋ 🖖 👌 🤌 🤏 ✌️ 🤞 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ 👍 👎 ✊ 👊 🤛 🤜 👏 🙌 👐 🤲 🤝 🙏 ✍️ 💅 " +
                "🤳 💪 🦾 🦵 🦶 👂 👃 🧠 👀 👁️ 👅 👄 👶 🧒 👦 👧 🧑 👨 👩 🧓 👴 👵 🙋 🙆 🙅 🤷 🤦 🙇 🫶 🫰 🫱 🫲 🫳 🫴 🫵 🫷 🫸"
        ),
        Triple(
            "Nature", "🐻",
            "🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🙈 🙉 🙊 🐔 🐧 🐦 🐤 🦆 🦅 🦉 🦇 🐺 🐗 🐴 🦄 🐝 🐛 " +
                "🦋 🐌 🐞 🐜 🐢 🐍 🦎 🐙 🦑 🦀 🐠 🐟 🐬 🐳 🦈 🐊 🐘 🦒 🦓 🐪 🌵 🎄 🌲 🌳 🌴 🌱 🌿 ☘️ 🍀 🍁 🍂 🍃 " +
                "🌺 🌻 🌹 🌷 🌼 🌸 💐 🌈 ☀️ ⛅ ☁️ ⛈️ ❄️ ☃️ ⚡ 🔥 💧 🌊 🌙 ⭐ 🌟 ✨ 🌍"
        ),
        Triple(
            "Food", "🍔",
            "🍏 🍎 🍐 🍊 🍋 🍌 🍉 🍇 🍓 🫐 🍈 🍒 🍑 🥭 🍍 🥥 🥝 🍅 🍆 🥑 🥦 🥬 🥒 🌶️ 🌽 🥕 🧄 🧅 🥔 🍠 🥐 🍞 " +
                "🥖 🧀 🥚 🍳 🥞 🧇 🥓 🥩 🍗 🍖 🌭 🍔 🍟 🍕 🥪 🌮 🌯 🥗 🍝 🍜 🍲 🍣 🍱 🍤 🍙 🍚 🍦 🍩 🍪 🎂 🍰 🧁 " +
                "🍫 🍬 🍭 🍿 ☕ 🍵 🧃 🥤 🍺 🍻 🥂 🍷 🍸 🍹"
        ),
        Triple(
            "Activity", "⚽",
            "⚽ 🏀 🏈 ⚾ 🥎 🎾 🏐 🏉 🎱 🏓 🏸 🏒 🥍 🏏 ⛳ 🏹 🎣 🥊 🥋 ⛸️ 🎿 🏂 🏋️ 🤸 🚴 🏆 🥇 🥈 🥉 🎖️ 🎯 🎮 " +
                "🕹️ 🎲 🧩 🎭 🎨 🎬 🎤 🎧 🎼 🎹 🥁 🎷 🎺 🎸 🎻 🎳"
        ),
        Triple(
            "Travel", "🚗",
            "🚗 🚕 🚙 🚌 🚎 🏎️ 🚓 🚑 🚒 🚚 🚜 🏍️ 🛵 🚲 🛴 ✈️ 🛫 🛬 🚀 🛸 🚁 ⛵ 🚤 🛳️ 🚂 🚆 🚇 🚉 🏠 🏡 🏢 🏥 " +
                "🏦 🏨 🏫 ⛪ 🕌 🗽 🗼 🏰 🌉 🎡 🎢 ⛰️ 🏔️ 🌋 🏝️ 🏖️ 🌅 🌃 🌆"
        ),
        Triple(
            "Objects", "💡",
            "⌚ 📱 💻 ⌨️ 🖥️ 🖨️ 🖱️ 💾 📷 📹 🎥 📞 ☎️ 📺 📻 ⏰ 🔋 🔌 💡 🔦 💰 💳 💎 🔧 🔨 ⚙️ 🔒 🔓 🔑 🧲 " +
                "💊 💉 🧬 🔬 🔭 📡 🧹 🧺 🛒 🎁 🎈 🎀 🎉 📦 📌 📎 ✂️ 📝 📚 📖 📅 📊 ✉️ 📧 🗑️"
        ),
        Triple(
            "Symbols", "❤️",
            "❤️ 🧡 💛 💚 💙 💜 🖤 🤍 🤎 💔 ❣️ 💕 💞 💓 💗 💖 💘 💝 💯 💢 💥 💫 💦 💨 💤 ✅ ❌ ❓ ❗ ‼️ ⚠️ " +
                "♻️ ➕ ➖ ✔️ ➡️ ⬅️ ⬆️ ⬇️ 🔄 🔔 🔕 🔊 🔇 ©️ ®️ ™️ 🆗 🆕 🔝 ▶️ ⏸️ ⏹️"
        )
    )
}
