package app.meineschule.expressive.net

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import java.io.FileInputStream

/**
 * „Datenwächter“: lokales VPN ohne Gegenstelle. Alle ANDEREN Apps werden in das VPN geleitet und dort verworfen
 * (kein Internet für sie), diese App ist ausgenommen und verbindet normal. Es verlässt kein Datenverkehr das Gerät über dieses VPN.
 */
class DataGuardVpn : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var worker: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stop(); stopSelf(); return START_NOT_STICKY }
        // Neustart durch das System (intent == null), obwohl der Nutzer den Wächter ausgeschaltet hat → nicht wieder aufbauen.
        if (intent == null && (application as? app.meineschule.expressive.MsdApp)?.container?.prefs?.dataGuard?.value != true) { stop(); stopSelf(); return START_NOT_STICKY }
        if (tun == null) {
            tun = try {
                Builder().setSession("MeineSchule Datenwächter")
                    .addAddress("10.77.0.2", 32).addAddress("fd00:77::2", 128)
                    .addRoute("0.0.0.0", 0).addRoute("::", 0)
                    .addDisallowedApplication(packageName)
                    .setBlocking(true).establish()
            } catch (e: Exception) { null }
            val fd = tun
            if (fd == null) { running = false; stopSelf(); return START_NOT_STICKY }
            running = true
            worker = Thread({ // Pakete lesen und verwerfen, damit der Puffer nicht volläuft
                val buf = ByteArray(32767); val ins = FileInputStream(fd.fileDescriptor)
                try { while (!Thread.currentThread().isInterrupted && ins.read(buf) >= 0) { } } catch (_: Exception) {}
            }, "dataguard").apply { isDaemon = true; start() }
        }
        return START_STICKY
    }

    override fun onRevoke() { stop(); super.onRevoke() }
    override fun onDestroy() { stop(); super.onDestroy() }
    // Wichtig: Das System hält den Dienst gebunden, stopSelf() allein beendet das VPN nicht – der Tunnel muss selbst geschlossen werden.
    private fun stop() { running = false; worker?.interrupt(); worker = null; runCatching { tun?.close() }; tun = null }

    companion object {
        const val ACTION_STOP = "stop"
        val state = kotlinx.coroutines.flow.MutableStateFlow(false)
        var running: Boolean get() = state.value; set(v) { state.value = v }
        /** `null` = Berechtigung vorhanden; sonst Intent für die System-Abfrage. */
        fun permissionIntent(ctx: Context): Intent? = VpnService.prepare(ctx)
        fun start(ctx: Context) { ctx.startService(Intent(ctx, DataGuardVpn::class.java)) }
        fun stop(ctx: Context) { ctx.startService(Intent(ctx, DataGuardVpn::class.java).setAction(ACTION_STOP)) }
    }
}
