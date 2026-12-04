package it.elmacs.roadbook4x4

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Guida vocale: sintesi vocale di Android in italiano, abbassa la musica mentre parla. */
@CapacitorPlugin(name = "Voice")
class VoicePlugin : Plugin() {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var seq = 0
    private val pending = ConcurrentHashMap<String, PluginCall>()
    private var focus: AudioFocusRequest? = null
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    override fun load() {
        tts = TextToSpeech(context) { st ->
            ready = st == TextToSpeech.SUCCESS
            if (ready) {
                tts?.let {
                    val r = it.setLanguage(Locale.ITALIAN)
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) it.setLanguage(Locale.getDefault())
                    it.setAudioAttributes(attrs)
                    it.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) = finish(id, "done")
                        override fun onStop(id: String?, interrupted: Boolean) = finish(id, "stopped")
                        @Deprecated("") override fun onError(id: String?) = finish(id, "error")
                    })
                }
            }
        }
    }

    private fun finish(id: String?, how: String) {
        val c = id?.let { pending.remove(it) }
        if (pending.isEmpty()) releaseFocus()
        c?.resolve(JSObject().put("result", how))
    }

    private fun am() = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private fun takeFocus() {
        if (focus != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val f = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
            am().requestAudioFocus(f); focus = f
        }
    }

    private fun releaseFocus() {
        focus?.let { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) am().abandonAudioFocusRequest(it) }
        focus = null
    }

    @PluginMethod
    fun status(call: PluginCall) { call.resolve(JSObject().put("ready", ready)) }

    /** speak({text, flush}): si risolve quando la frase è finita (done/stopped/error). */
    @PluginMethod
    fun speak(call: PluginCall) {
        val t = tts
        val text = call.getString("text") ?: ""
        if (t == null || !ready || text.isBlank()) { call.resolve(JSObject().put("result", "unavailable")); return }
        val flush = call.getBoolean("flush", false) ?: false
        val id = "rb" + (++seq)
        pending[id] = call
        takeFocus()
        val p = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f) }
        t.setSpeechRate((call.getFloat("rate", 1.05f) ?: 1.05f))
        if (t.speak(text, if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, p, id) != TextToSpeech.SUCCESS) finish(id, "error")
    }

    @PluginMethod
    fun stop(call: PluginCall) {
        try { tts?.stop() } catch (_: Exception) {}
        val ids = pending.keys.toList(); ids.forEach { finish(it, "stopped") }
        releaseFocus(); call.resolve()
    }

    override fun handleOnDestroy() {
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        tts = null; releaseFocus()
    }
}
