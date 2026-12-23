package com.example.nx500

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.provider.MediaStore
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class DownloadTask(
    val fileName: String,
    val url: String,
    val video: Boolean,
    val raw: Boolean,
    val size: Long,
    val key: String
)

data class DownloadState(
    val active: Boolean = false,
    val completed: Int = 0,
    val total: Int = 0,
    val currentFile: String = "",
    val filePercent: Int = 0,
    val message: String = "",
    val cancelled: Boolean = false
)

class DownloadService : Service() {
    companion object {
        const val CHANNEL_ID = "nx500_downloads"
        const val NOTIF_ID = 4091
        const val ACTION_CANCEL = "com.example.nx500.ACTION_CANCEL_DOWNLOAD"
        const val EXTRA_TASKS = "tasks"
        const val EXTRA_LANG = "lang"
    }

    inner class LocalBinder : Binder() {
        fun service(): DownloadService = this@DownloadService
    }

    private val binder = LocalBinder()
    private val queue = ConcurrentLinkedQueue<DownloadTask>()
    private val executor = Executors.newSingleThreadExecutor()
    private val cancelled = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private val totalCount = AtomicInteger(0)
    private val doneCount = AtomicInteger(0)

    @Volatile private var currentFuture: Future<*>? = null
    @Volatile private var currentStream: InputStream? = null
    @Volatile private var currentUri: Uri? = null
    @Volatile private var currentName: String = ""
    @Volatile private var currentPercent: Int = 0
    @Volatile private var lastMessage: String = ""
    @Volatile private var lang: String = "it"
    @Volatile private var wifiLock: WifiManager.WifiLock? = null
    @Volatile private var wifiBoundOnce = false

    private val listeners = mutableSetOf<(DownloadState) -> Unit>()

    private fun t(itText: String, en: String, es: String, fr: String, de: String) = when (lang) {
        "en" -> en
        "es" -> es
        "fr" -> fr
        "de" -> de
        else -> itText
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    fun addListener(cb: (DownloadState) -> Unit) {
        synchronized(listeners) { listeners.add(cb) }
        cb(currentState())
    }

    fun removeListener(cb: (DownloadState) -> Unit) {
        synchronized(listeners) { listeners.remove(cb) }
    }

    fun currentState(): DownloadState = DownloadState(
        active = running.get() || queue.isNotEmpty(),
        completed = doneCount.get(),
        total = totalCount.get(),
        currentFile = currentName,
        filePercent = currentPercent,
        message = lastMessage,
        cancelled = cancelled.get()
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_LANG)?.let { lang = it }

        if (intent?.action == ACTION_CANCEL) {
            cancelAll()
            return START_NOT_STICKY
        }

        val items = parseTasks(intent)
        if (items.isNotEmpty()) {
            cancelled.set(false)
            queue.addAll(items)
            totalCount.addAndGet(items.size)
            ensureForeground()
            notifyProgress()
            publish()
            startWorkerIfNeeded()
        }
        return START_NOT_STICKY
    }

    fun cancelAll() {
        cancelled.set(true)
        queue.clear()
        totalCount.set(0)
        doneCount.set(0)
        currentFuture?.cancel(true)
        try { currentStream?.close() } catch (_: Exception) {}
        currentUri?.let { uri ->
            try { contentResolver.delete(uri, null, null) } catch (_: Exception) {}
        }
        currentUri = null
        currentName = ""
        currentPercent = 0
        lastMessage = t("Download annullato", "Download cancelled", "Descarga cancelada", "Téléchargement annulé", "Download abgebrochen")
        releaseWifiLock()
        publish()
        stopForegroundCompat(removeNotif = true)
        getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        stopSelf()
    }

    private fun startWorkerIfNeeded() {
        if (!running.compareAndSet(false, true)) return
        wifiBoundOnce = false
        acquireWifiLock()
        currentFuture = executor.submit {
            try {
                while (!cancelled.get()) {
                    val task = queue.poll() ?: break
                    currentName = task.fileName
                    currentPercent = 0
                    lastMessage = "${t("Scarico", "Downloading", "Descargando", "Téléchargement", "Lade herunter")} ${task.fileName}"
                    notifyProgress()
                    publish()

                    try {
                        val uri = downloadOne(task)
                        if (cancelled.get()) {
                            uri?.let { runCatching { contentResolver.delete(it, null, null) } }
                            break
                        }
                        doneCount.incrementAndGet()
                        currentPercent = 100
                        lastMessage = "${t("Salvata:", "Saved:", "Guardada:", "Enregistrée :", "Gespeichert:")} ${task.fileName}"
                        notifyProgress()
                        publish()
                    } catch (e: Exception) {
                        if (!cancelled.get()) {
                            lastMessage = "${t("Errore", "Error", "Error", "Erreur", "Fehler")} ${task.fileName}: ${e.message ?: "I/O"}"
                            notifyProgress()
                            publish()
                        }
                    }
                }
            } finally {
                val wasCancelled = cancelled.get()
                val done = doneCount.get()
                val tot = totalCount.get()

                running.set(false)
                currentFuture = null
                currentStream = null
                currentUri = null
                currentName = ""
                currentPercent = 0
                totalCount.set(0)
                doneCount.set(0)
                releaseWifiLock()

                stopForegroundCompat(removeNotif = true)
                val nm = getSystemService(NotificationManager::class.java)
                nm.cancel(NOTIF_ID)
                if (!wasCancelled && tot > 0) {
                    val of = t("di", "of", "de", "sur", "von")
                    val doneLabel = t("Completati", "Completed", "Completados", "Terminés", "Abgeschlossen")
                    showFinishedNotification("$doneLabel $done $of $tot")
                }
                publish()
                stopSelf()
            }
        }
    }

    private fun downloadOne(task: DownloadTask): Uri? {
        if (!wifiBoundOnce) {
            bindWifiIfAvailable()
            wifiBoundOnce = true
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, task.fileName)
            put(
                MediaStore.MediaColumns.MIME_TYPE,
                when {
                    task.video -> "video/mp4"
                    task.raw -> "image/x-samsung-srw"
                    else -> "image/jpeg"
                }
            )
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                when {
                    task.video -> "Movies/NX Photo"
                    task.raw -> "Pictures/NX Photo raw"
                    else -> "Pictures/NX Photo"
                }
            )
        }
        val store = if (task.video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Images.Media.EXTERNAL_CONTENT_URI

        val target = contentResolver.insert(store, values) ?: return null
        currentUri = target

        val (input, conn, totalBytes) = openStream(task.url, task.size)
        currentStream = input
        try {
            val out = contentResolver.openOutputStream(target) ?: throw IllegalStateException("OutputStream null")
            out.use { output ->
                input.use { inp ->
                    val buf = ByteArray(128 * 1024)
                    var copied = 0L
                    var lastPublish = 0L
                    while (!cancelled.get() && !Thread.currentThread().isInterrupted) {
                        val read = inp.read(buf)
                        if (read < 0) break
                        output.write(buf, 0, read)
                        copied += read
                        if (totalBytes > 0) {
                            val pct = ((copied * 100) / totalBytes).toInt().coerceIn(0, 100)
                            val now = System.currentTimeMillis()
                            if (pct != currentPercent && (now - lastPublish > 300 || pct == 100)) {
                                currentPercent = pct
                                lastPublish = now
                                notifyProgress()
                                publish()
                            }
                        }
                    }
                    output.flush()
                }
            }
            if (cancelled.get()) {
                contentResolver.delete(target, null, null)
                return null
            }
            return target
        } catch (e: Exception) {
            runCatching { contentResolver.delete(target, null, null) }
            throw e
        } finally {
            conn?.disconnect()
            currentStream = null
            currentUri = null
        }
    }

    private fun openStream(url: String, fallbackSize: Long): Triple<InputStream, HttpURLConnection?, Long> {
        if (url.startsWith("content:")) {
            val uri = Uri.parse(url)
            val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException("URI error")
            val size = if (fallbackSize > 0) fallbackSize else {
                contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getLong(0) else -1L
                } ?: -1L
            }
            return Triple(input, null, size)
        }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", "SEC_RVF_ML_Pixel")
            connectTimeout = 8000
            readTimeout = 25000
        }
        val len = conn.contentLengthLong.takeIf { it > 0 } ?: fallbackSize
        return Triple(conn.inputStream, conn, len)
    }

    private fun bindWifiIfAvailable() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val wifi = cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        if (wifi != null) cm.bindProcessToNetwork(wifi)
    }

    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wm.createWifiLock(mode, "nx500_download_lock").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWifiLock() {
        wifiLock?.let { if (it.isHeld) runCatching { it.release() } }
        wifiLock = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(CHANNEL_ID, "NX Link Downloads", NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
        }
    }

    private fun ensureForeground() {
        val notif = buildProgressNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun notifyProgress() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildProgressNotification())
    }

    private fun buildProgressNotification(): Notification {
        val tot = totalCount.get().coerceAtLeast(1)
        val done = doneCount.get().coerceAtMost(tot)
        val of = t("di", "of", "de", "sur", "von")
        val cancelLabel = t("Annulla", "Cancel", "Cancelar", "Annuler", "Abbrechen")

        val openIntent = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = PendingIntent.getService(
            this, 2, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_LANG, lang),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)

        return builder
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("NX Link · $done $of $tot")
            .setContentText(if (currentName.isNotEmpty()) "$currentName ($currentPercent%)" else lastMessage)
            .setProgress(tot * 100, (done * 100 + currentPercent).coerceAtMost(tot * 100), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, cancelLabel, cancelIntent).build())
            .build()
    }

    private fun showFinishedNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        val openIntent = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        val n = builder
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("NX Link")
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        nm.notify(NOTIF_ID + 1, n)
    }

    private fun stopForegroundCompat(removeNotif: Boolean) {
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(if (removeNotif) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(removeNotif)
        }
    }

    private fun publish() {
        val st = currentState()
        val copy = synchronized(listeners) { listeners.toList() }
        copy.forEach { it(st) }
    }

    private fun parseTasks(intent: Intent?): List<DownloadTask> {
        val raw = intent?.getStringArrayListExtra(EXTRA_TASKS) ?: return emptyList()
        return raw.mapNotNull { line ->
            val parts = line.split("\u001F")
            if (parts.size < 6) null
            else DownloadTask(
                fileName = parts[0],
                url = parts[1],
                video = parts[2] == "1",
                raw = parts[3] == "1",
                size = parts[4].toLongOrNull() ?: 0L,
                key = parts[5]
            )
        }
    }

    override fun onDestroy() {
        releaseWifiLock()
        executor.shutdownNow()
        super.onDestroy()
    }
}