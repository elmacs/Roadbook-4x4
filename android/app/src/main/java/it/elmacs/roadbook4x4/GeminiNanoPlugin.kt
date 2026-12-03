package it.elmacs.roadbook4x4

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.ModelPreference
import com.google.mlkit.genai.prompt.ModelReleaseStage
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import com.google.mlkit.genai.prompt.generationConfig
import com.google.mlkit.genai.prompt.modelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Gemini Nano sul dispositivo (AICore) esposto alla web app: status, download, generate. */
@CapacitorPlugin(name = "GeminiNano")
class GeminiNanoPlugin : Plugin() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var model: GenerativeModel? = null

    private fun model(): GenerativeModel =
        model ?: Generation.getClient(
            generationConfig {
                modelConfig = modelConfig {
                    releaseStage = ModelReleaseStage.STABLE
                    preference = ModelPreference.FULL
                }
            }
        ).also { model = it }

    private fun err(call: PluginCall, e: Throwable) =
        call.reject(e.message ?: e.javaClass.simpleName)

    @PluginMethod
    fun status(call: PluginCall) {
        scope.launch {
            try {
                val s = model().checkStatus()
                val name = runCatching { model().getBaseModelName() }.getOrNull()
                val res = JSObject()
                res.put("status", when (s) {
                    FeatureStatus.AVAILABLE -> "available"
                    FeatureStatus.DOWNLOADABLE -> "downloadable"
                    FeatureStatus.DOWNLOADING -> "downloading"
                    else -> "unavailable"
                })
                res.put("model", name ?: "")
                call.resolve(res)
            } catch (e: Throwable) { err(call, e) }
        }
    }

    @PluginMethod
    fun download(call: PluginCall) {
        scope.launch {
            try {
                var failure: Throwable? = null
                model().download().collect { st ->
                    val ev = JSObject()
                    when (st) {
                        is DownloadStatus.DownloadStarted -> { ev.put("event", "started"); ev.put("total", st.bytesToDownload) }
                        is DownloadStatus.DownloadProgress -> { ev.put("event", "progress"); ev.put("done", st.totalBytesDownloaded) }
                        is DownloadStatus.DownloadFailed -> { ev.put("event", "failed"); failure = st.e }
                        else -> ev.put("event", "completed")
                    }
                    notifyListeners("download", ev)
                }
                failure?.let { throw it }
                call.resolve()
            } catch (e: Throwable) { err(call, e) }
        }
    }

    @PluginMethod
    fun generate(call: PluginCall) {
        val prompt = call.getString("prompt")
        if (prompt.isNullOrBlank()) { call.reject("prompt mancante"); return }
        val system = call.getString("system") ?: ""
        val image = call.getString("image")
        val maxTokens = call.getInt("maxOutputTokens") ?: 3000
        scope.launch {
            try {
                val bmp: Bitmap? = withContext(Dispatchers.Default) {
                    image?.let {
                        val bytes = Base64.decode(it.substringAfter(","), Base64.DEFAULT)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                }
                val req = if (bmp != null) {
                    generateContentRequest(SystemInstruction(system), ImagePart(bmp), TextPart(prompt)) {
                        temperature = 0.1f
                        topK = 16
                        candidateCount = 1
                        maxOutputTokens = maxTokens
                    }
                } else {
                    generateContentRequest(SystemInstruction(system), TextPart(prompt)) {
                        temperature = 0.1f
                        topK = 16
                        candidateCount = 1
                        maxOutputTokens = maxTokens
                    }
                }
                val resp = model().generateContent(req)
                val c = resp.candidates.firstOrNull()
                val res = JSObject()
                res.put("text", c?.text ?: "")
                res.put("finishReason", c?.finishReason?.toString() ?: "")
                call.resolve(res)
            } catch (e: Throwable) { err(call, e) }
        }
    }

    override fun handleOnDestroy() {
        model?.close()
        scope.cancel()
        super.handleOnDestroy()
    }
}
