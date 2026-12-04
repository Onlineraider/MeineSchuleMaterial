package app.meineschule.expressive.net

import okhttp3.Dispatcher

/**
 * Datensparmodus für sehr langsame Verbindungen (≈ 64 kbit/s):
 * lange Timeouts, wenig parallele Anfragen, kleinere Bilder, kein automatisches Laden von Bildern/Vorschauen, seltenes Nachladen.
 */
object LowData {
    @Volatile var on: Boolean = false
        private set
    val dispatcher = Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 16 }

    fun set(v: Boolean) { on = v; dispatcher.maxRequestsPerHost = if (v) 2 else 16 }
    /** Bildbreite begrenzen: im Sparmodus höchstens 360 px. */
    fun width(w: Int) = if (on) minOf(w, 360) else w
    /** Abfrageintervall für Nachladen (ms): im Sparmodus deutlich seltener. */
    fun poll(normal: Long) = if (on) normal * 8 else normal
}
