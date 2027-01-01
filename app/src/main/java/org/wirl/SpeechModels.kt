package org.wirl

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executors

/**
 * The on-phone speech model, shared by everything that dictates (the bubble and the Wirl keyboard), so the two never
 * hold a model each. One model is kept loaded at a time: asking for another frees the previous one.
 *
 * Loading and freeing run in order on one background worker, never on the main thread: freeing waits for a load or
 * transcription in progress (seconds for SenseVoice), so on the main thread a quick second swipe froze the screen.
 */
object SpeechModels {
    private const val TAG = "SpeechModels"

    private val work = Executors.newSingleThreadExecutor { Thread(it, "wirl-model") }
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var holder: ModelHolder? = null
    @Volatile private var key: Pair<WhisperModel, Int>? = null

    /** The model that is, or will be, loaded. */
    val currentModel: WhisperModel? get() = key?.first

    /** The holder for [model], kept loaded between dictations. Switching models frees the previous one. */
    @Synchronized
    fun holderFor(context: Context, model: WhisperModel, threads: Int): ModelHolder {
        val wanted = model to threads
        holder?.takeIf { key == wanted }?.let { return it }
        holder?.let { old -> runCatching { work.execute { old.unload() } } }
        val store = WhisperApp.store(context.applicationContext)
        val created = ModelHolder(
            load = {
                val loaded = when (model.engine) {
                    ModelEngine.WHISPER -> WhisperTranscriber.load(store.fileFor(model.spec), threads)
                    ModelEngine.SENSE_VOICE -> SenseVoiceTranscriber.load(store.dirFor(model.spec), threads, model.language.modelCode)
                }
                loaded ?: run {
                    // A file that won't load is damaged. Remove it, so later dictations use Google until it's downloaded again.
                    Log.e(TAG, "model ${model.fileName} couldn't be loaded; deleting it")
                    store.delete(model.spec)
                    null
                }
            },
            now = { System.currentTimeMillis() },
            schedule = { delay, task -> main.postDelayed({ runCatching { work.execute(task) } }, delay) },
        )
        holder = created
        key = wanted
        return created
    }

    /**
     * Loads [model] in the background, so the first dictation doesn't wait for it. Skipped if another model has been
     * asked for by the time its turn comes, or if the model isn't on the phone or its engine won't load.
     */
    fun preload(context: Context, model: WhisperModel, threads: Int) {
        if (!ModelLibraries.loads(model)) return
        if (!WhisperApp.store(context.applicationContext).isReady(model.spec)) return
        val wanted = holderFor(context, model, threads)
        runCatching { work.execute { if (holder === wanted) wanted.get() } }
    }
}
