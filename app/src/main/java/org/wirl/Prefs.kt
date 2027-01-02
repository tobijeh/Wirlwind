package org.wirl

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** Settings storage. The API key lives in EncryptedSharedPreferences; everything else is plain. */
class Prefs(context: Context) {
    private val app = context.applicationContext

    val plain: SharedPreferences = app.getSharedPreferences("wirl", Context.MODE_PRIVATE)

    private val secure: SharedPreferences by lazy { secureFactory(app) }

    var apiKey: String
        get() = secure.getString(KEY_API_KEY, "").orEmpty()
        set(value) = secure.edit().putString(KEY_API_KEY, value.trim()).apply()

    var bubbleEnabled: Boolean
        get() = plain.getBoolean(KEY_BUBBLE_ENABLED, true)
        set(value) = plain.edit().putBoolean(KEY_BUBBLE_ENABLED, value).apply()

    init {
        // Settings version 2 turns dictation cleanup on for everyone once. Earlier versions could have saved it as off.
        if (plain.getInt(KEY_SETTINGS_VERSION, 1) < 2) {
            plain.edit().putBoolean(KEY_DICTATION_CLEANUP, true).putInt(KEY_SETTINGS_VERSION, 2).apply()
        }
        if (plain.getInt(KEY_SETTINGS_VERSION, 1) < 3) {
            // Version 3: the cleanup prompt is built in. Earlier custom prompts are discarded, not kept as style notes.
            plain.edit().remove(KEY_PROMPT).putInt(KEY_SETTINGS_VERSION, 3).apply()
        }
        if (plain.getInt(KEY_SETTINGS_VERSION, 1) < 4) {
            // Version 4: dictionary entries get sync ids and timestamps (docs/sync-protocol.md). The getter migrates.
            plain.edit().putString(KEY_DICTIONARY, DictionaryJson.encode(dictionary))
                .putInt(KEY_SETTINGS_VERSION, 4).apply()
        }
        if (plain.getInt(KEY_SETTINGS_VERSION, 1) < 5) {
            // Version 5: the Multilingual model is gone. Its users move to English · Fast, and its file is deleted. The
            // dictation language setting is no longer used: each model's language decides it.
            val editor = plain.edit()
            if (plain.getString(KEY_WHISPER_MODEL, null) == REMOVED_MULTILINGUAL) editor.putString(KEY_WHISPER_MODEL, WhisperModel.FAST.name)
            editor.putInt(KEY_SETTINGS_VERSION, 5).apply()
            runCatching {
                java.io.File(app.filesDir, "whisper/$REMOVED_MULTILINGUAL_FILE").delete()
                java.io.File(app.filesDir, "whisper/$REMOVED_MULTILINGUAL_FILE.part").delete()
            }
        }
        if (plain.getInt(KEY_SETTINGS_VERSION, 1) < 6) {
            // Version 6: Google's recognizer is no longer a choice, only the backup. Anyone who chose it goes back to
            // the model on the phone.
            plain.edit().remove(KEY_DICTATION_ENGINE).putInt(KEY_SETTINGS_VERSION, 6).apply()
        }
        if (plain.getInt(KEY_SETTINGS_VERSION, 1) < 7) {
            // Version 7: the thread count is no longer a setting (it changed speed only). Forget any saved choice.
            plain.edit().remove(KEY_WHISPER_THREADS).putInt(KEY_SETTINGS_VERSION, 7).apply()
        }
    }

    /** Run the dictated text through the cleanup instructions. Off inserts exactly what was said. */
    var dictationCleanup: Boolean
        get() = plain.getBoolean(KEY_DICTATION_CLEANUP, true)
        set(value) = plain.edit().putBoolean(KEY_DICTATION_CLEANUP, value).apply()

    /** The Whisper model. Fast (base.en) by default. */
    var whisperModel: WhisperModel
        get() = WhisperModel.fromKey(plain.getString(KEY_WHISPER_MODEL, null))
        set(value) = plain.edit().putString(KEY_WHISPER_MODEL, value.name).apply()

    /**
     * The models turned on for quick switch (Settings › Dictation), which a vertical swipe on the recording bubble moves
     * between. Always includes [whisperModel]. Unset means only [whisperModel].
     */
    var activeModels: Set<WhisperModel>
        get() {
            val saved = plain.getString(KEY_ACTIVE_MODELS, null)
                ?.split(',')
                ?.mapNotNull { name -> WhisperModel.entries.firstOrNull { it.name == name } }
                .orEmpty()
            return saved.toSet() + whisperModel
        }
        set(value) = plain.edit().putString(KEY_ACTIVE_MODELS, value.sortedBy { it.ordinal }.joinToString(",") { it.name }).apply()

    /** Shows the Diagnostics screen in Settings. Logging runs either way. */
    var developerOptions: Boolean
        get() = plain.getBoolean(KEY_DEVELOPER_OPTIONS, false)
        set(value) = plain.edit().putBoolean(KEY_DEVELOPER_OPTIONS, value).apply()

    /** Threads for on-phone transcription: always four (fewer on a phone with fewer cores). Not a setting. */
    val whisperThreads: Int
        get() = WhisperPrompt.threadsFor(Runtime.getRuntime().availableProcessors())

    /** Whether model downloads may use mobile data. Off by default: downloads wait for Wi-Fi. */
    var allowMobileData: Boolean
        get() = plain.getBoolean(KEY_ALLOW_MOBILE_DATA, false)
        set(value) = plain.edit().putBoolean(KEY_ALLOW_MOBILE_DATA, value).apply()

    /** Whether the one-time "download the speech model" offer has been shown. */
    var modelOfferShown: Boolean
        get() = plain.getBoolean(KEY_MODEL_OFFER_SHOWN, false)
        set(value) = plain.edit().putBoolean(KEY_MODEL_OFFER_SHOWN, value).apply()

    /** The Wirl keyboard's letters now: one of [keyboardLanguages], switched by holding or swiping the space bar. */
    var keyboardLanguage: KeyboardLanguage
        get() {
            val saved = KeyboardLanguage.entries.firstOrNull { it.name == plain.getString(KEY_KEYBOARD_LANGUAGE, null) } ?: KeyboardLanguage.ENGLISH
            val on = keyboardLanguages
            return if (saved in on) saved else KeyboardLanguage.entries.first { it in on }
        }
        set(value) = plain.edit().putString(KEY_KEYBOARD_LANGUAGE, value.name).apply()

    /**
     * The keyboard languages the user turned on (Settings › Keyboard), never empty. Until they choose, English, plus
     * Hebrew for anyone already typing in it.
     */
    var keyboardLanguages: Set<KeyboardLanguage>
        get() {
            val saved = plain.getString(KEY_KEYBOARD_LANGUAGES, null)
            val on = if (saved == null) {
                val current = KeyboardLanguage.entries.firstOrNull { it.name == plain.getString(KEY_KEYBOARD_LANGUAGE, null) }
                setOfNotNull(KeyboardLanguage.ENGLISH, current)
            } else {
                saved.split(',').mapNotNull { n -> KeyboardLanguage.entries.firstOrNull { it.name == n } }.toSet()
            }
            return on.ifEmpty { setOf(KeyboardLanguage.ENGLISH) }
        }
        set(value) = plain.edit().putString(KEY_KEYBOARD_LANGUAGES, value.ifEmpty { setOf(KeyboardLanguage.ENGLISH) }.joinToString(",") { it.name }).apply()

    /** How tall the Wirl keyboard's keys are, in dp (the slider on Settings › Keyboard). */
    var keyboardKeyDp: Int
        get() = KeyboardHeight.clamp(plain.getInt(KEY_KEYBOARD_HEIGHT, KeyboardHeight.DEFAULT_DP))
        set(value) = plain.edit().putInt(KEY_KEYBOARD_HEIGHT, KeyboardHeight.clamp(value)).apply()

    /** How far the Wirl keyboard moves a touch up to meet where the finger aimed, learned as you type ([TouchLift]). */
    var keyboardTouchLift: Float
        get() = plain.getFloat(KEY_KEYBOARD_TOUCH_LIFT, TouchLift.START)
        set(value) = plain.edit().putFloat(KEY_KEYBOARD_TOUCH_LIFT, value).apply()

    /** The Wirl keyboard fixes obvious typos as you type, and shows word suggestions (Settings › Keyboard). On by default. */
    var keyboardAutocorrect: Boolean
        get() = plain.getBoolean(KEY_KEYBOARD_AUTOCORRECT, true)
        set(value) = plain.edit().putBoolean(KEY_KEYBOARD_AUTOCORRECT, value).apply()

    /**
     * What holding Ask on the Wirl keyboard does (Settings › Keyboard): cleans up the text in the box at once (true, the
     * default), or listens while held and sends the instruction on release (false, walkie-talkie). A tap always starts an
     * instruction.
     */
    var askHoldCleans: Boolean
        get() = plain.getBoolean(KEY_ASK_HOLD_CLEANS, true)
        set(value) = plain.edit().putBoolean(KEY_ASK_HOLD_CLEANS, value).apply()

    /** Emoji recently typed on the Wirl keyboard, most recent first. Not a setting, so Reset to defaults keeps it. */
    var recentEmoji: List<String>
        get() = plain.getString(KEY_RECENT_EMOJI, null)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()
        set(value) = plain.edit().putString(KEY_RECENT_EMOJI, value.joinToString(" ")).apply()

    /** The streams muted for a restart, kept so they can be restored if the service is killed while they're muted. */
    val mutedStreams: MutedStreamStore = object : MutedStreamStore {
        override fun load(): Set<Int> =
            plain.getString(KEY_MUTED_STREAMS, "").orEmpty().split(",").mapNotNull { it.toIntOrNull() }.toSet()

        override fun save(streams: Set<Int>) {
            plain.edit().putString(KEY_MUTED_STREAMS, streams.joinToString(",")).apply()
        }
    }

    /** Recognition language tag, or blank for the phone's language. */
    var dictationLanguage: String
        get() = plain.getString(KEY_DICTATION_LANGUAGE, "").orEmpty()
        set(value) = plain.edit().putString(KEY_DICTATION_LANGUAGE, value).apply()

    /** Whether the on-device language pack for [language] was last seen installed. Read by dictation. */
    fun onDevicePackInstalled(language: String): Boolean = plain.getBoolean(KEY_PACK_PREFIX + language, false)

    fun setOnDevicePackInstalled(language: String, installed: Boolean) {
        plain.edit().putBoolean(KEY_PACK_PREFIX + language, installed).apply()
    }

    /** The last dictation attempts, newest last. */
    var diagnostics: List<DiagnosticEntry>
        get() = DiagnosticsStore.decode(plain.getString(KEY_DIAGNOSTICS, "[]").orEmpty())
        set(value) = plain.edit().putString(KEY_DIAGNOSTICS, DiagnosticsStore.encode(value)).apply()

    /** Briefly turn the bubble green with a check when a dictation has been typed. */
    var showDoneCheck: Boolean
        get() = plain.getBoolean(KEY_SHOW_DONE_CHECK, true)
        set(value) = plain.edit().putBoolean(KEY_SHOW_DONE_CHECK, value).apply()

    /** Optional notes about how the user writes, appended to the built-in cleanup prompt. Empty by default. */
    var styleNotes: String
        get() = plain.getString(KEY_STYLE_NOTES, "").orEmpty()
        set(value) = plain.edit().putString(KEY_STYLE_NOTES, value.trim()).apply()

    /** Set once the first-run checklist has been shown, so it opens once automatically. */
    var setupShown: Boolean
        get() = plain.getBoolean(KEY_SETUP_SHOWN, false)
        set(value) = plain.edit().putBoolean(KEY_SETUP_SHOWN, value).apply()

    /** Whether the last dictation test found a working recognizer. Read by the setup checklist. */
    var engineTestPassed: Boolean
        get() = plain.getBoolean(KEY_ENGINE_TEST_PASSED, false)
        set(value) = plain.edit().putBoolean(KEY_ENGINE_TEST_PASSED, value).apply()

    /** Bubble diameter in dp, 40 to 80. */
    var bubbleSizeDp: Int
        get() = plain.getInt(KEY_BUBBLE_SIZE, DEFAULT_BUBBLE_SIZE_DP).coerceIn(MIN_BUBBLE_SIZE_DP, MAX_BUBBLE_SIZE_DP)
        set(value) = plain.edit().putInt(KEY_BUBBLE_SIZE, value).apply()

    /** Bubble opacity in percent, 30 to 100. */
    var bubbleOpacity: Int
        get() = plain.getInt(KEY_BUBBLE_OPACITY, DEFAULT_BUBBLE_OPACITY).coerceIn(MIN_BUBBLE_OPACITY, MAX_BUBBLE_OPACITY)
        set(value) = plain.edit().putInt(KEY_BUBBLE_OPACITY, value).apply()

    /** Which glyph the floating bubble shows. Unknown values fall back to the Wirl swirl. */
    var bubbleIcon: String
        get() = BubbleIcons.find(plain.getString(KEY_BUBBLE_ICON, BubbleIcons.DEFAULT)).id
        set(value) = plain.edit().putString(KEY_BUBBLE_ICON, value).apply()

    /** What the last cleanup did, shown on the settings screen so failures can be read later. */
    var lastResult: String
        get() = plain.getString(KEY_LAST_RESULT, "No cleanups yet").orEmpty()
        set(value) = plain.edit().putString(KEY_LAST_RESULT, value).apply()

    /**
     * Personal dictionary in the sync entry format, tombstones included. Unreadable data reads as an empty
     * dictionary. Entries saved before sync existed get an id and `updatedAt = now` the first time they're read.
     */
    var dictionary: List<DictionaryEntry>
        get() {
            val stored = runCatching { DictionaryJson.decode(plain.getString(KEY_DICTIONARY, "[]").orEmpty()) }
                .getOrDefault(emptyList())
            val migrated = DictionarySync.migrate(stored, System.currentTimeMillis())
            if (migrated != stored) plain.edit().putString(KEY_DICTIONARY, DictionaryJson.encode(migrated)).apply()
            return migrated
        }
        set(value) = plain.edit()
            .putString(KEY_DICTIONARY, DictionaryJson.encode(DictionarySync.migrate(value, System.currentTimeMillis())))
            .apply()

    /** This phone's device id in the sync group's device list, a UUID made once and kept (docs/sync-protocol.md §4). */
    val syncPhoneId: String
        get() = plain.getString(KEY_SYNC_PHONE_ID, null)?.takeIf { DictionarySync.isUuid(it) }
            ?: DictionarySync.newId().also { plain.edit().putString(KEY_SYNC_PHONE_ID, it).apply() }

    /**
     * Paired computers (mailbox sync, protocol v2), with their group secrets. Kept in the encrypted store.
     * Pairings from the Wi-Fi version (protocol v1, [KEY_PAIRED_COMPUTERS_V1]) can't sync any more: the first read
     * drops them and sets [syncRepairNotice], so the user is told once to pair again.
     */
    var pairedComputers: List<PairedComputer>
        get() {
            dropV1Pairings()
            return PairedComputer.decodeList(runCatching { secure.getString(KEY_PAIRED_COMPUTERS, "[]") }.getOrNull())
        }
        set(value) = secure.edit().putString(KEY_PAIRED_COMPUTERS, PairedComputer.encodeList(value)).apply()

    private fun dropV1Pairings() {
        val old = runCatching { secure.getString(KEY_PAIRED_COMPUTERS_V1, null) }.getOrNull() ?: return
        val hadAny = runCatching { org.json.JSONArray(old).length() > 0 }.getOrDefault(false)
        runCatching { secure.edit().remove(KEY_PAIRED_COMPUTERS_V1).apply() }
        if (hadAny) syncRepairNotice = true
    }

    /** Show "Pair again with your computer's new code" once, after Wi-Fi pairings were dropped. */
    var syncRepairNotice: Boolean
        get() = plain.getBoolean(KEY_SYNC_REPAIR_NOTICE, false)
        set(value) = plain.edit().putBoolean(KEY_SYNC_REPAIR_NOTICE, value).apply()

    /** Saved bubble position, or null if the bubble has never been moved. */
    var bubblePosition: Pair<Int, Int>?
        get() = if (plain.contains(KEY_BUBBLE_X)) {
            plain.getInt(KEY_BUBBLE_X, 0) to plain.getInt(KEY_BUBBLE_Y, 0)
        } else null
        set(value) {
            if (value == null) return
            plain.edit().putInt(KEY_BUBBLE_X, value.first).putInt(KEY_BUBBLE_Y, value.second).apply()
        }

    /** Puts every setting back to its default. Keeps the API key and the dictionary. */
    fun resetToDefaults() {
        plain.edit().apply { RESETTABLE_KEYS.forEach { remove(it) } }.apply()
    }

    companion object {
        /**
         * Opens the encrypted store. Tests replace it with an in-memory store, because Robolectric has no Android keystore.
         */
        var secureFactory: (Context) -> SharedPreferences = { app ->
            val masterKey = MasterKey.Builder(app)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                app,
                "wirl_secure",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }

        const val KEY_API_KEY = "api_key"
        const val KEY_BUBBLE_ENABLED = "bubble_enabled"
        const val KEY_PROMPT = "system_prompt"
        const val KEY_BUBBLE_X = "bubble_x"
        const val KEY_BUBBLE_Y = "bubble_y"
        const val KEY_BUBBLE_SIZE = "bubble_size_dp"
        const val KEY_BUBBLE_OPACITY = "bubble_opacity"
        const val KEY_BUBBLE_ICON = "bubble_icon"
        const val KEY_LAST_RESULT = "last_result"
        const val KEY_DICTIONARY = "dictionary"
        const val KEY_DICTATION_CLEANUP = "dictation_cleanup"
        const val KEY_DICTATION_ENGINE = "dictation_engine"
        const val KEY_WHISPER_MODEL = "whisper_model"
        const val KEY_ACTIVE_MODELS = "active_models"
        /** The removed Multilingual model's saved name and file (settings version 5). */
        const val REMOVED_MULTILINGUAL = "MULTILINGUAL"
        const val REMOVED_MULTILINGUAL_FILE = "ggml-base-q5_1.bin"
        const val KEY_ALLOW_MOBILE_DATA = "allow_mobile_data"
        const val KEY_DEVELOPER_OPTIONS = "developer_options"
        const val KEY_WHISPER_THREADS = "whisper_threads"
        const val KEY_MODEL_OFFER_SHOWN = "model_offer_shown"
        const val KEY_KEYBOARD_LANGUAGE = "keyboard_language"
        const val KEY_KEYBOARD_HEIGHT = "keyboard_height"
        const val KEY_KEYBOARD_AUTOCORRECT = "keyboard_autocorrect"
        const val KEY_KEYBOARD_TOUCH_LIFT = "keyboard_touch_lift"
        const val KEY_ASK_HOLD_CLEANS = "keyboard_ask_hold_cleans"
        const val KEY_KEYBOARD_LANGUAGES = "keyboard_languages"
        const val KEY_RECENT_EMOJI = "recent_emoji"
        const val KEY_MUTED_STREAMS = "muted_streams"
        const val KEY_DIAGNOSTICS = "diagnostics"
        const val KEY_SETTINGS_VERSION = "settings_version"
        const val KEY_STYLE_NOTES = "style_notes"
        const val KEY_ENGINE_TEST_PASSED = "engine_test_passed"
        const val KEY_SETUP_SHOWN = "setup_shown"
        const val KEY_SYNC_PHONE_ID = "sync_phone_id"
        /** Mailbox pairings (protocol v2). */
        const val KEY_PAIRED_COMPUTERS = "paired_computers_v2"

        /** Wi-Fi pairings (protocol v1), dropped on first read. */
        const val KEY_PAIRED_COMPUTERS_V1 = "paired_computers"
        const val KEY_SYNC_REPAIR_NOTICE = "sync_repair_notice"

        /** Settings reset by "Reset to defaults". The API key and the dictionary are kept. */
        val RESETTABLE_KEYS = listOf(
            KEY_BUBBLE_ENABLED, KEY_BUBBLE_X, KEY_BUBBLE_Y, KEY_BUBBLE_SIZE, KEY_BUBBLE_OPACITY, KEY_BUBBLE_ICON,
            KEY_SHOW_DONE_CHECK, KEY_STYLE_NOTES, KEY_DICTATION_CLEANUP,
            KEY_DICTATION_LANGUAGE, KEY_PROMPT, KEY_DICTATION_ENGINE, KEY_WHISPER_MODEL, KEY_ACTIVE_MODELS, KEY_KEYBOARD_LANGUAGE, KEY_KEYBOARD_HEIGHT, KEY_KEYBOARD_AUTOCORRECT, KEY_KEYBOARD_TOUCH_LIFT, KEY_ASK_HOLD_CLEANS, KEY_KEYBOARD_LANGUAGES, KEY_ALLOW_MOBILE_DATA,
            KEY_DEVELOPER_OPTIONS, KEY_WHISPER_THREADS,
        )
        const val KEY_PACK_PREFIX = "onDevicePack_"
        const val KEY_DICTATION_LANGUAGE = "dictation_language"
        const val KEY_SHOW_DONE_CHECK = "show_done_check"

        const val MIN_BUBBLE_SIZE_DP = 40
        const val MAX_BUBBLE_SIZE_DP = 80
        const val DEFAULT_BUBBLE_SIZE_DP = 56
        const val MIN_BUBBLE_OPACITY = 30
        const val MAX_BUBBLE_OPACITY = 100
        const val DEFAULT_BUBBLE_OPACITY = 100

    }
}
