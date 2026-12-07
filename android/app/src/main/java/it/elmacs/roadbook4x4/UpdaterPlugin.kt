package it.elmacs.roadbook4x4

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Aggiornamento dentro l'app: scarica l'APK della release nella cache (con avanzamento
 * nell'app e in una notifica) e apre l'installatore di Android. La conferma resta ad Android.
 */
@CapacitorPlugin(name = "Updater")
class UpdaterPlugin : Plugin() {
    companion object {
        const val CH = "roadbook_update"
        const val NOTIF_ID = 4711
    }

    @Volatile private var busy = false

    private fun apkFile(): File = File(File(context.cacheDir, "update").apply { mkdirs() }, "roadbook-4x4.apk")

    private fun notify(text: String, done: Long, total: Long, ongoing: Boolean) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CH) == null) {
                nm.createNotificationChannel(NotificationChannel(CH, "Aggiornamenti", NotificationManager.IMPORTANCE_LOW))
            }
            val b = NotificationCompat.Builder(context, CH)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Roadbook 4x4")
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(ongoing)
            if (ongoing) {
                if (total > 0) b.setProgress(100, (done * 100 / total).toInt(), false) else b.setProgress(0, 0, true)
            } else {
                b.setSmallIcon(android.R.drawable.stat_sys_download_done).setAutoCancel(true)
            }
            nm.notify(NOTIF_ID, b.build())
        } catch (_: Exception) {}
    }

    private fun cancelNotif() {
        try { (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID) } catch (_: Exception) {}
    }

    /** download({url}) → {path,size}; eventi "progress" {done,total}. */
    @PluginMethod
    fun download(call: PluginCall) {
        val url = call.getString("url")
        if (url.isNullOrBlank()) { call.reject("url mancante"); return }
        if (busy) { call.reject("download già in corso"); return }
        busy = true
        Thread {
            val out = apkFile()
            val tmp = File(out.parentFile, out.name + ".part")
            try {
                var u = URL(url)
                var conn: HttpURLConnection? = null
                var hops = 0
                while (conn == null) { // segue i redirect (github.com → objects.githubusercontent.com)
                    val cn = u.openConnection() as HttpURLConnection
                    conn = cn
                    cn.instanceFollowRedirects = false
                    cn.connectTimeout = 20000; cn.readTimeout = 30000
                    cn.setRequestProperty("Accept", "application/octet-stream")
                    val code = cn.responseCode
                    if (code in 300..399 && hops < 6) {
                        val loc = cn.getHeaderField("Location") ?: throw Exception("redirect senza destinazione")
                        u = URL(u, loc); cn.disconnect(); hops++; conn = null; continue
                    }
                    if (code != 200) throw Exception("HTTP $code")
                }
                val c = conn!!
                val total = c.contentLengthLong
                var done = 0L; var lastPct = -1; var lastT = 0L
                notify("Scarico l'aggiornamento…", 0, total, true)
                c.inputStream.use { inp ->
                    tmp.outputStream().use { os ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = inp.read(buf); if (n < 0) break
                            os.write(buf, 0, n); done += n
                            val pct = if (total > 0) (done * 100 / total).toInt() else -1
                            val now = System.currentTimeMillis()
                            if (pct != lastPct && now - lastT > 300) {
                                lastPct = pct; lastT = now
                                notifyListeners("progress", JSObject().put("done", done).put("total", total))
                                notify("Scarico l'aggiornamento… " + (if (pct >= 0) "$pct%" else "${done / 1048576} MB"), done, total, true)
                            }
                        }
                    }
                }
                c.disconnect()
                if (total > 0 && done != total) throw Exception("download incompleto")
                if (out.exists()) out.delete()
                if (!tmp.renameTo(out)) throw Exception("salvataggio non riuscito")
                notifyListeners("progress", JSObject().put("done", done).put("total", if (total > 0) total else done))
                notify("Aggiornamento scaricato: tocca Installa nell'app", done, done, false)
                call.resolve(JSObject().put("path", out.absolutePath).put("size", done))
            } catch (e: Exception) {
                try { tmp.delete() } catch (_: Exception) {}
                cancelNotif()
                call.reject(e.message ?: "download non riuscito")
            } finally { busy = false }
        }.start()
    }

    /** canInstall() → {value}: permesso "installare app sconosciute" già concesso? */
    @PluginMethod
    fun canInstall(call: PluginCall) {
        val ok = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()
        call.resolve(JSObject().put("value", ok))
    }

    /** openInstallSettings(): apre l'impostazione "installare app sconosciute" per questa app. */
    @PluginMethod
    fun openInstallSettings(call: PluginCall) {
        try {
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
            call.resolve()
        } catch (e: Exception) { call.reject(e.message ?: "impostazioni non aperte") }
    }

    /** install(): apre l'installatore di Android sull'APK scaricato. */
    @PluginMethod
    fun install(call: PluginCall) {
        val f = apkFile()
        if (!f.exists()) { call.reject("APK non scaricato"); return }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                call.resolve(JSObject().put("needPermission", true)); return
            }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f)
            val i = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
            cancelNotif()
            call.resolve(JSObject().put("needPermission", false))
        } catch (e: Exception) { call.reject(e.message ?: "installatore non aperto") }
    }
}
