package it.elmacs.roadbook4x4

import android.graphics.BitmapFactory
import android.util.Base64
import com.getcapacitor.JSArray
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/** OCR sul dispositivo (ML Kit Text Recognition v2, modello latino incluso): righe con riquadri in pixel. */
@CapacitorPlugin(name = "TextOcr")
class TextOcrPlugin : Plugin() {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    @PluginMethod
    fun recognize(call: PluginCall) {
        val image = call.getString("image")
        if (image.isNullOrBlank()) { call.reject("immagine mancante"); return }
        val bytes = try { Base64.decode(image.substringAfter(","), Base64.DEFAULT) } catch (e: Exception) { call.reject("immagine non valida"); return }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        if (bmp == null) { call.reject("immagine non valida"); return }
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { r ->
                val lines = JSArray()
                for (b in r.textBlocks) for (l in b.lines) {
                    val bb = l.boundingBox ?: continue
                    val o = JSObject()
                    o.put("text", l.text)
                    o.put("x0", bb.left); o.put("y0", bb.top); o.put("x1", bb.right); o.put("y1", bb.bottom)
                    o.put("conf", l.confidence.toDouble())
                    // parole singole: righe unite tra vignette vicine vengono separate lato app
                    val words = JSArray()
                    for (w in l.elements) {
                        val wb = w.boundingBox ?: continue
                        val wo = JSObject()
                        wo.put("text", w.text)
                        wo.put("x0", wb.left); wo.put("y0", wb.top); wo.put("x1", wb.right); wo.put("y1", wb.bottom)
                        words.put(wo)
                    }
                    o.put("words", words)
                    lines.put(o)
                }
                val res = JSObject()
                res.put("lines", lines)
                res.put("width", bmp.width)
                res.put("height", bmp.height)
                call.resolve(res)
            }
            .addOnFailureListener { e -> call.reject(e.message ?: "OCR non riuscito") }
    }

    override fun handleOnDestroy() {
        recognizer.close()
        super.handleOnDestroy()
    }
}
