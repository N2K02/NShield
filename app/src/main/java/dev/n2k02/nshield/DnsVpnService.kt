package dev.n2k02.nshield

import android.app.*
import android.content.Intent
import android.net.*
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

/** Narrow DNS-only route. No default route, no app traffic forwarding, no MITM. */
class DnsVpnService : VpnService() {
    private val running = AtomicBoolean(false)
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var request: HttpsURLConnection? = null
    @Volatile private var worker: Thread? = null
    private val cm get() = getSystemService(ConnectivityManager::class.java)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (intent?.action != "start") { stopSelf(); return START_NOT_STICKY }
        if (!running.compareAndSet(false, true)) return START_NOT_STICKY
        try {
            check(NativeCore.available) { "Native engine unavailable" }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("shield", "DNS filtering", NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getService(this, 1, Intent(this, DnsVpnService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startForeground(1, Notification.Builder(this, "shield").setSmallIcon(R.drawable.ic_shield).setContentTitle("NShield DNS filtering").setContentText("DNS-only; not a full VPN").addAction(Notification.Action.Builder(null, "Stop", stop).build()).setOngoing(true).build())
            val fd = Builder().setSession("NShield DNS only").setMtu(1500).setBlocking(true)
                .addAddress("10.111.0.2", 32).addRoute("10.111.0.53", 32).addDnsServer("10.111.0.53")
                .addAddress("fd11:1100::2", 128).addRoute("fd11:1100::53", 128).addDnsServer("fd11:1100::53")
                .addDisallowedApplication(packageName).establish() ?: error("VPN consent required")
            tun = fd
            val rules = getSharedPreferences("shield", MODE_PRIVATE).getString("rules", Rules.DEFAULT) ?: Rules.DEFAULT
            ShieldState.status.value = "DNS filtering active"
            ShieldState.log("DNS-only VPN established")
            worker = Thread({ runTunnel(fd, rules) }, "NShield-DNS").also { it.start() }
        } catch (e: Exception) { ShieldState.log("Start failed: " + e.javaClass.simpleName); stopSelf() }
        return START_NOT_STICKY
    }

    private fun runTunnel(fd: ParcelFileDescriptor, rules: String) {
        try {
            // The descriptor is owned by this service. Closing it interrupts blocking read.
            val input = FileInputStream(fd.fileDescriptor)
            val output = FileOutputStream(fd.fileDescriptor)
            val buffer = ByteArray(1500)
            while (running.get()) {
                val size = input.read(buffer)
                if (size <= 0) break
                val packet = buffer.copyOf(size)
                val question = NativeCore.query(packet) ?: continue
                val answer = if (NativeCore.blocked(question, rules)) {
                    ShieldState.blocked.value += 1
                    NativeCore.error(question, 3)
                } else {
                    val upstream = resolve(question)
                    if (upstream != null && NativeCore.reply(packet, upstream) != null) {
                        ShieldState.allowed.value += 1
                        upstream
                    } else {
                        ShieldState.failed.value += 1
                        NativeCore.error(question, 2)
                    }
                }
                if (!running.get()) break
                if (answer != null) NativeCore.reply(packet, answer)?.let { output.write(it) }
            }
        } catch (e: Exception) {
            if (running.get()) ShieldState.log("DNS worker stopped: " + e.javaClass.simpleName)
        } finally { if (running.get()) stopSelf() }
    }

    private fun resolve(question: ByteArray): ByteArray? {
        // This process is explicitly excluded from this DNS-only VPN. Use its
        // actual default network; never force a secondary network or bypass another VPN.
        val network = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(network) ?: return null
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
        val connection = try { network.openConnection(URL("https://dns.google/dns-query")) as HttpsURLConnection } catch (_: Exception) { return null }
        request = connection
        return try {
            if (!running.get()) return null
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/dns-message")
            connection.setRequestProperty("Accept", "application/dns-message")
            connection.setFixedLengthStreamingMode(question.size)
            connection.outputStream.use { it.write(question) }
            if (connection.responseCode != 200 || connection.contentType?.substringBefore(';')?.trim() != "application/dns-message") return null
            val body = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val b = ByteArray(1024)
                while (true) {
                    val n = input.read(b)
                    if (n == -1) break
                    if (out.size() + n > 4096 || !running.get()) return null
                    out.write(b, 0, n)
                }
                out.toByteArray()
            }
            if (cm.activeNetwork != network) null else body
        } catch (_: Exception) { null }
        finally { connection.disconnect(); request = null }
    }

    override fun onRevoke() { stopSelf(); super.onRevoke() }
    override fun onDestroy() {
        running.set(false)
        request?.disconnect()
        try { tun?.close() } catch (_: Exception) {}
        tun = null
        worker?.interrupt()
        worker = null
        ShieldState.status.value = "Stopped"
        ShieldState.log("VPN stopped")
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
