package it.elmacs.roadbook4x4

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin

/** start/update/stop del servizio in primo piano usato durante l'estrazione. */
@CapacitorPlugin(name = "KeepAlive")
class KeepAlivePlugin : Plugin() {
    @PluginMethod
    fun start(call: PluginCall) {
        try {
            val i = Intent(context, KeepAliveService::class.java).putExtra(KeepAliveService.EXTRA_TEXT, call.getString("text") ?: "Estrazione in corso…")
            ContextCompat.startForegroundService(context, i)
            call.resolve()
        } catch (e: Exception) { call.reject(e.message ?: "servizio non avviato") }
    }

    @PluginMethod
    fun update(call: PluginCall) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(KeepAliveService.NOTIF_ID, KeepAliveService.build(context, call.getString("text") ?: "", true))
        } catch (_: Exception) {}
        call.resolve()
    }

    @PluginMethod
    fun stop(call: PluginCall) {
        try { context.stopService(Intent(context, KeepAliveService::class.java)) } catch (_: Exception) {}
        val done = call.getString("done")
        if (!done.isNullOrBlank()) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(KeepAliveService.DONE_ID, KeepAliveService.build(context, done, false))
            } catch (_: Exception) {}
        }
        call.resolve()
    }
}
