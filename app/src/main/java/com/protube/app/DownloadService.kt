package com.protube.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Download service: video/audio ko 4 parallel connections se chunks mein download karta hai,
 * zarurat ho to video+audio jodta hai, phir Movies/ProTube ya Music/ProTube mein save karta hai.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val active = AtomicInteger(0)
    private val ids = AtomicInteger(2000)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val summary = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("ProTube downloads")
            .setContentText("Download chal raha hai")
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(
            this, FG_ID, summary, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )

        active.incrementAndGet()
        val nid = ids.incrementAndGet()
        val title = intent.getStringExtra(TITLE) ?: "video"
        scope.launch {
            try {
                val where = process(intent, nid, title)
                finish(nid, title, "Saved: $where", true)
            } catch (e: Exception) {
                finish(nid, title, "Fail: ${e.message}", false)
            } finally {
                if (active.decrementAndGet() == 0) {
                    ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    // ---------------------------------------------------------------- main flow

    private suspend fun process(i: Intent, nid: Int, title: String): String {
        val vUrl = i.getStringExtra(VIDEO_URL)
        val aUrl = i.getStringExtra(AUDIO_URL)
        val ext = i.getStringExtra(EXT) ?: "mp4"
        val webm = i.getBooleanExtra(WEBM, false)
        val audioOnly = vUrl == null

        val safe = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(80).ifEmpty { "video" }
        val dir = externalCacheDir ?: cacheDir
        val tmpV = File(dir, "$safe.v.tmp")
        val tmpA = File(dir, "$safe.a.tmp")
        val muxed = File(dir, "$safe.mux.$ext")

        val done = AtomicLong(0)
        val totalAll = (vUrl?.let { contentLength(it) } ?: 0L).coerceAtLeast(0) +
                (aUrl?.let { contentLength(it) } ?: 0L).coerceAtLeast(0)

        try {
            coroutineScope {
                val ticker = launch {
                    while (isActive) {
                        delay(700)
                        progress(nid, title, done.get(), totalAll)
                    }
                }
                val jobs = ArrayList<Deferred<Unit>>()
                if (vUrl != null) jobs += async { fetch(vUrl, tmpV, done) }
                if (aUrl != null) jobs += async { fetch(aUrl, tmpA, done) }
                jobs.awaitAll()
                ticker.cancel()
            }

            val finalFile: File
            val mime: String
            when {
                vUrl != null && aUrl != null -> {
                    status(nid, title, "Video aur audio jod rahe hain...")
                    Muxer.mux(tmpV, tmpA, muxed, webm)
                    finalFile = muxed
                    mime = if (webm) "video/webm" else "video/mp4"
                }
                vUrl != null -> {
                    finalFile = tmpV
                    mime = if (ext == "webm") "video/webm" else "video/mp4"
                }
                else -> {
                    finalFile = tmpA
                    mime = if (ext == "webm") "audio/webm" else "audio/mp4"
                }
            }
            status(nid, title, "Save ho raha hai...")
            return saveToStorage(finalFile, "$safe.$ext", mime, audioOnly)
        } finally {
            tmpV.delete(); tmpA.delete(); muxed.delete()
        }
    }

    // ---------------------------------------------------------------- download

    private suspend fun fetch(url: String, dest: File, done: AtomicLong) {
        val total = contentLength(url)
        if (total <= 0) {
            singleDownload(url, dest, done)
            return
        }
        coroutineScope {
            RandomAccessFile(dest, "rw").use { raf ->
                raf.setLength(total)
                val ch = raf.channel
                val chunk = 4L shl 20
                val sem = Semaphore(4)
                val jobs = ArrayList<Deferred<Unit>>()
                var start = 0L
                while (start < total) {
                    val s = start
                    val e = minOf(s + chunk, total) - 1
                    jobs += async { sem.withPermit { getRange(url, s, e, ch, done) } }
                    start = e + 1
                }
                jobs.awaitAll()
            }
        }
    }

    private fun getRange(url: String, s: Long, e: Long, ch: FileChannel, done: AtomicLong) {
        var attempt = 0
        while (true) {
            try {
                val req = Request.Builder()
                    .url("$url&range=$s-$e")
                    .header("User-Agent", DownloaderImpl.USER_AGENT)
                    .build()
                client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    val body = r.body ?: throw IOException("empty body")
                    val src = body.byteStream()
                    val buf = ByteArray(64 * 1024)
                    var pos = s
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        ch.write(ByteBuffer.wrap(buf, 0, n), pos)
                        pos += n
                        done.addAndGet(n.toLong())
                    }
                    if (pos != e + 1) throw IOException("adhoori download")
                }
                return
            } catch (ex: IOException) {
                if (++attempt >= 3) throw ex
            }
        }
    }

    private fun singleDownload(url: String, dest: File, done: AtomicLong) {
        val req = Request.Builder().url(url)
            .header("User-Agent", DownloaderImpl.USER_AGENT).build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val body = r.body ?: throw IOException("empty body")
            dest.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                val src = body.byteStream()
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done.addAndGet(n.toLong())
                }
            }
        }
    }

    private fun contentLength(url: String): Long {
        Regex("[?&]clen=(\\d+)").find(url)?.let { return it.groupValues[1].toLong() }
        return try {
            val req = Request.Builder().url(url).head()
                .header("User-Agent", DownloaderImpl.USER_AGENT).build()
            client.newCall(req).execute().use { it.header("Content-Length")?.toLongOrNull() ?: -1L }
        } catch (e: IOException) {
            -1L
        }
    }

    // ---------------------------------------------------------------- save

    private fun saveToStorage(src: File, name: String, mime: String, audio: Boolean): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val folder = (if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/ProTube"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = if (audio)
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = contentResolver.insert(collection, values)
                ?: throw IOException("File save nahi ho payi")
            contentResolver.openOutputStream(uri)!!.use { out ->
                src.inputStream().use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            return folder
        } else {
            val base = Environment.getExternalStoragePublicDirectory(
                if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
            )
            val dir = File(base, "ProTube").apply { mkdirs() }
            val dest = File(dir, name)
            src.copyTo(dest, overwrite = true)
            MediaScannerConnection.scanFile(this, arrayOf(dest.path), arrayOf(mime), null)
            return dir.path
        }
    }

    // ---------------------------------------------------------------- notifications

    private fun nm() = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

    private fun progress(nid: Int, title: String, done: Long, total: Long) {
        val pct = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(if (total > 0) "$pct%" else "Download ho raha hai")
            .setProgress(100, pct, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        nm().notify(nid, n)
    }

    private fun status(nid: Int, title: String, text: String) {
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        nm().notify(nid, n)
    }

    private fun finish(nid: Int, title: String, text: String, ok: Boolean) {
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(if (ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        nm().notify(nid, n)
    }

    companion object {
        const val TITLE = "title"
        const val VIDEO_URL = "video_url"
        const val AUDIO_URL = "audio_url"
        const val EXT = "ext"
        const val WEBM = "webm"
        private const val CHANNEL = "downloads"
        private const val FG_ID = 1001
    }
}
