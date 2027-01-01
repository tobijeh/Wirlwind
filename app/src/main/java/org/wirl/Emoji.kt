package org.wirl

/**
 * The emoji page of the Wirl keyboard: recently used first, then common emoji by category. Single emoji only, with no
 * skin-tone variants, so every one shows on older phones too.
 */
object Emoji {
    data class Category(val icon: String, val emoji: List<String>)

    private fun split(s: String): List<String> = s.trim().split(Regex("\\s+"))

    val CATEGORIES = listOf(
        Category("😀", split("😀 😃 😄 😁 😆 😅 😂 🤣 😊 😇 🙂 🙃 😉 😌 😍 🥰 😘 😗 😙 😚 😋 😛 😝 😜 🤪 🤨 🧐 🤓 😎 🤩 🥳 😏 😒 😞 😔 😟 😕 🙁 😣 😖 😫 😩 🥺 😢 😭 😤 😠 😡 🤯 😳 🥵 🥶 😱 😨 😰 😥 😓 🤗 🤔 🤭 🤫 🤥 😶 😐 😑 😬 🙄 😯 😦 😧 😮 😲 🥱 😴 🤤 😪 😵 🤐 🥴 🤢 🤮 🤧 😷 🤒 🤕 🤑 🤠 😈 👻 💀 🤖 💩")),
        Category("👋", split("👋 🤚 🖐 ✋ 🖖 👌 🤏 ✌️ 🤞 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ 👍 👎 ✊ 👊 🤛 🤜 👏 🙌 👐 🤲 🤝 🙏 ✍️ 💪 🦾 👀 👁 👄 🧠 👶 🧒 👦 👧 🧑 👨 👩 🧓 👴 👵 🙋 🙇 🤦 🤷 💁 🙆 🙅 🏃 🚶 💃 🕺 👪 👫")),
        Category("❤️", split("❤️ 🧡 💛 💚 💙 💜 🤎 🖤 🤍 💔 ❣️ 💕 💞 💓 💗 💖 💘 💝 💟 💯 💢 💥 💫 💦 💨 🕳 💬 🗨 💭 💤 ✨ 🔥 ⭐ 🌟 ⚡ 🎉 🎊 🎈 🎁")),
        Category("🐶", split("🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🙈 🙉 🙊 🐔 🐧 🐦 🐤 🦆 🦅 🦉 🐺 🐴 🦄 🐝 🦋 🐌 🐞 🐢 🐍 🐙 🐠 🐟 🐬 🐳 🦈 🐘 🦒 🐑 🐐 🐈 🐕 🌵 🌲 🌳 🌴 🌱 🌿 🍀 🍁 🍂 🌷 🌹 🌺 🌸 🌼 🌻 🌞 🌝 🌙 ⭐ 🌈 ☀️ ⛅ ☁️ 🌧 ⛈ ❄️ ☃️ 🌊")),
        Category("🍎", split("🍎 🍐 🍊 🍋 🍌 🍉 🍇 🍓 🍒 🍑 🥭 🍍 🥥 🥝 🍅 🥑 🥦 🥬 🥒 🌶 🌽 🥕 🥔 🍞 🥐 🥖 🧀 🥚 🍳 🥞 🥓 🍗 🍖 🌭 🍔 🍟 🍕 🥪 🌮 🌯 🥗 🍝 🍜 🍲 🍛 🍣 🍱 🥟 🍤 🍙 🍚 🍘 🥠 🍦 🍰 🎂 🍮 🍭 🍬 🍫 🍿 🍩 🍪 🥛 ☕ 🍵 🧃 🥤 🍺 🍻 🥂 🍷 🍸 🍹")),
        Category("⚽", split("⚽ 🏀 🏈 ⚾ 🎾 🏐 🏉 🎱 🏓 🏸 🥅 ⛳ 🏹 🎣 🥊 🥋 ⛸ 🎿 🏂 🏋️ 🚴 🏊 🧘 🏆 🥇 🥈 🥉 🏅 🎖 🎫 🎟 🎭 🎨 🎬 🎤 🎧 🎼 🎹 🥁 🎷 🎺 🎸 🎻 🎲 🎯 🎳 🎮 🧩")),
        Category("🚗", split("🚗 🚕 🚙 🚌 🚎 🏎 🚓 🚑 🚒 🚐 🚚 🚛 🚜 🛵 🚲 🛴 🚨 🚔 🚍 🚘 🚖 ✈️ 🛫 🛬 🚀 🛸 🚁 ⛵ 🚤 🛳 ⛴ 🚢 ⚓ 🚧 ⛽ 🚏 🗺 🗽 🗼 🏰 🏯 🏟 🎡 🎢 🎠 ⛲ 🏖 🏝 🏜 🌋 ⛰ 🏔 🏕 🏠 🏡 🏢 🏥 🏦 🏨 🏫 ⛪ 🕌 🕍 🌃 🌆 🌇")),
        Category("💡", split("⌚ 📱 💻 ⌨️ 🖥 🖨 🖱 💽 💾 💿 📀 📷 📸 📹 🎥 📞 ☎️ 📺 📻 ⏰ ⌛ ⏳ 🔋 🔌 💡 🔦 🕯 💸 💵 💰 💳 💎 ⚖️ 🔧 🔨 🛠 🔩 ⚙️ 🔑 🗝 🚪 🛏 🛋 🚿 🛁 🧴 🧹 🧺 🛒 🎁 📦 📫 ✉️ 📩 📝 📄 📃 📑 📊 📈 📉 📅 📆 📌 📍 📎 🖊 ✏️ 🔍 🔒 🔓 📚 📖")),
        Category("🔣", split("✅ ☑️ ✔️ ❌ ❎ ➕ ➖ ➗ ✖️ ❓ ❔ ❗ ❕ ‼️ ⁉️ 💲 ♻️ ⚠️ 🚫 ⛔ 📛 🔞 ♨️ 🆗 🆕 🆒 🆓 🆙 🔝 🔜 🔛 🔙 🔚 ▶️ ⏸ ⏹ ⏺ ⏭ ⏮ ⏩ ⏪ 🔀 🔁 🔂 ⬆️ ⬇️ ⬅️ ➡️ ↩️ ↪️ 🔴 🟠 🟡 🟢 🔵 🟣 ⚫ ⚪ 🟥 🟩 🟦 ⬛ ⬜ 🔶 🔷 ♠️ ♥️ ♦️ ♣️ 🎵 🎶 ™️ ©️ ®️")),
    )

    /** How many recently used emoji are kept. */
    const val RECENT_MAX = 32

    /** [recent] with [used] moved to the front, without duplicates, at most [RECENT_MAX]. */
    fun addRecent(recent: List<String>, used: String): List<String> =
        (listOf(used) + recent.filter { it != used }).take(RECENT_MAX)
}
