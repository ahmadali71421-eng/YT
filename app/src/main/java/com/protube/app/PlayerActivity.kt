package com.protube.app

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.protube.app.databinding.ActivityPlayerBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private lateinit var b: ActivityPlayerBinding
    private var player: ExoPlayer? = null
    private var info: StreamInfo? = null
    private var options: List<Option> = emptyList()
    private var current = -1
    private var fullscreen = false
    private var pending: DlChoice? = null

    data class Option(val label: String, val video: VideoStream, val audio: AudioStream?)

    data class DlChoice(
        val label: String,
        val videoUrl: String?,
        val audioUrl: String?,
        val ext: String,
        val webm: Boolean
    )

    private val storagePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val c = pending
            pending = null
            if (granted && c != null) startDownload(c)
            else toast("Storage permission chahiye")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.title.text = intent.getStringExtra("title") ?: ""
        applyPlayerHeight(false)

        b.playerView.setFullscreenButtonClickListener { enter -> setFullscreen(enter) }
        b.btnQuality.setOnClickListener { showQualityDialog() }
        b.btnDownload.setOnClickListener { showDownloadDialog() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (fullscreen) setFullscreen(false) else finish()
            }
        })

        val url = intent.getStringExtra("url")
        if (url == null) {
            finish()
            return
        }
        loadStream(url)
    }

    // ---------------------------------------------------------------- loading

    private fun loadStream(url: String) {
        b.loading.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val si = withContext(Dispatchers.IO) { StreamInfo.getInfo(url) }
                info = si
                b.title.text = si.name
                b.channel.text = si.uploaderName ?: ""
                options = buildOptions(si)

                val hls = si.hlsUrl
                if (si.streamType == StreamType.LIVE_STREAM && !hls.isNullOrEmpty()) {
                    b.btnQuality.text = "LIVE"
                    b.btnQuality.isEnabled = false
                    val p = ensurePlayer()
                    p.setMediaItem(MediaItem.fromUri(hls))
                    p.prepare()
                    p.playWhenReady = true
                } else if (options.isNotEmpty()) {
                    playOption(defaultIndex())
                } else if (!hls.isNullOrEmpty()) {
                    val p = ensurePlayer()
                    p.setMediaItem(MediaItem.fromUri(hls))
                    p.prepare()
                    p.playWhenReady = true
                } else {
                    showError("Is video ka stream nahi mila")
                }
            } catch (e: Exception) {
                showError("Error: ${e.message}")
            }
            b.loading.visibility = View.GONE
        }
    }

    private fun showError(msg: String) {
        b.status.text = msg
        b.status.visibility = View.VISIBLE
    }

    // ---------------------------------------------------------------- stream options

    private fun resNum(r: String?): Int = r?.takeWhile { it.isDigit() }?.toIntOrNull() ?: 0

    private fun family(f: MediaFormat?): String = f?.mimeType?.substringAfter('/') ?: ""

    private fun bestAudio(si: StreamInfo, fam: String): AudioStream? =
        si.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && family(it.format) == fam }
            .maxByOrNull { it.averageBitrate }

    private fun buildOptions(si: StreamInfo): List<Option> {
        val list = ArrayList<Option>()

        // video+audio saath wali streams (aam taur par 360p tak)
        val muxed = si.videoStreams.filter {
            it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
        }
        for (s in muxed) {
            list += Option("${s.resolution} (video+audio)", s, null)
        }
        val muxedRes = muxed.map { resNum(it.resolution) }.toSet()

        // sirf video wali streams (720p, 1080p, 4K...) + alag audio
        val videoOnly = si.videoOnlyStreams.filter {
            it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
        }
        for ((res, group) in videoOnly.groupBy { resNum(it.resolution) }) {
            if (res in muxedRes) continue
            val v = group.firstOrNull { family(it.format) == "mp4" } ?: group.first()
            val a = bestAudio(si, family(v.format)) ?: continue
            val ext = v.format?.suffix?.uppercase() ?: ""
            list += Option("${v.resolution} • $ext", v, a)
        }
        return list.sortedByDescending { resNum(it.video.resolution) }
    }

    private fun defaultIndex(): Int {
        // 720p ke aas-paas ki quality pehle chalao, warna pehli
        val idx = options.indexOfFirst { resNum(it.video.resolution) in 1..720 }
        return if (idx >= 0) idx else 0
    }

    // ---------------------------------------------------------------- playback

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val p = ExoPlayer.Builder(this).build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                toast("Play error (${error.errorCodeName}). Dusri quality try karo.")
            }
        })
        player = p
        b.playerView.player = p
        return p
    }

    private fun playOption(index: Int) {
        val opt = options[index]
        current = index
        val p = ensurePlayer()
        val pos = p.currentPosition

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(DownloaderImpl.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
        val factory = ProgressiveMediaSource.Factory(http)

        val videoSource = factory.createMediaSource(MediaItem.fromUri(opt.video.content))
        val audio = opt.audio
        val source: MediaSource = if (audio != null) {
            MergingMediaSource(videoSource, factory.createMediaSource(MediaItem.fromUri(audio.content)))
        } else videoSource

        p.setMediaSource(source)
        p.prepare()
        if (pos > 0) p.seekTo(pos)
        p.playWhenReady = true
        b.btnQuality.text = opt.label
    }

    private fun showQualityDialog() {
        if (options.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Quality")
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), current) { d, which ->
                playOption(which)
                d.dismiss()
            }
            .show()
    }

    // ---------------------------------------------------------------- download

    private fun showDownloadDialog() {
        val si = info ?: return
        val choices = ArrayList<DlChoice>()

        for (o in options) {
            val v = o.video
            val ext = v.format?.suffix ?: "mp4"
            choices += DlChoice(
                "🎬 ${o.label}",
                v.content,
                o.audio?.content,
                ext,
                family(v.format) == "webm"
            )
        }

        // sirf audio, original format (koi re-compress nahi)
        val audios = si.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .sortedByDescending { it.averageBitrate }
        for (a in audios) {
            val ext = a.format?.suffix ?: "m4a"
            val br = if (a.averageBitrate > 0) " • ${a.averageBitrate} kbps" else ""
            choices += DlChoice("🎵 ${ext.uppercase()}$br (original audio)", null, a.content, ext, ext == "webm")
        }

        if (choices.isEmpty()) {
            toast("Download ke liye stream nahi mila")
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Download")
            .setItems(choices.map { it.label }.toTypedArray()) { _, which ->
                startDownload(choices[which])
            }
            .show()
    }

    private fun startDownload(c: DlChoice) {
        if (Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pending = c
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        val i = Intent(this, DownloadService::class.java)
            .putExtra(DownloadService.TITLE, info?.name ?: "video")
            .putExtra(DownloadService.VIDEO_URL, c.videoUrl)
            .putExtra(DownloadService.AUDIO_URL, c.audioUrl)
            .putExtra(DownloadService.EXT, c.ext)
            .putExtra(DownloadService.WEBM, c.webm)
        ContextCompat.startForegroundService(this, i)
        toast("Download shuru ho gaya (notification dekho)")
    }

    // ---------------------------------------------------------------- fullscreen

    private fun applyPlayerHeight(full: Boolean) {
        val dm = resources.displayMetrics
        val lp = b.playerBox.layoutParams
        lp.height = if (full) ViewGroup.LayoutParams.MATCH_PARENT
        else minOf(dm.widthPixels, dm.heightPixels) * 9 / 16
        b.playerBox.layoutParams = lp
    }

    private fun setFullscreen(enter: Boolean) {
        fullscreen = enter
        val ctrl = WindowInsetsControllerCompat(window, window.decorView)
        if (enter) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            b.details.visibility = View.GONE
            applyPlayerHeight(true)
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            b.details.visibility = View.VISIBLE
            applyPlayerHeight(false)
            ctrl.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        player?.release()
        player = null
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
