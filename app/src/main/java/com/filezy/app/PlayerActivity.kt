package com.filezy.app

import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.MediaController
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import java.io.File

/** Mini audio / video player with next and previous buttons for the files of a folder. */
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATHS = "paths"
        const val EXTRA_INDEX = "index"
        private const val MENU_EDIT = 1
    }

    private var paths: Array<String> = emptyArray()
    private var index = 0
    private lateinit var video: VideoView
    private lateinit var controller: MediaController
    private lateinit var audioPanel: View
    private lateinit var art: ImageView
    private lateinit var audioTitle: TextView
    private lateinit var audioSub: TextView

    private var mp: MediaPlayer? = null
    private var wanted = -1 // newest seek position asked for, -1 = no seek running
    private var inFlight = -1
    private var resumeAt = 0
    private var playWhenReady = true

    /** VideoView alone jumps back to the last key frame on every seek, so seeking is done here. */
    private val control = object : MediaController.MediaPlayerControl {
        override fun start() = video.start()
        override fun pause() = video.pause()
        override fun getDuration() = video.duration
        override fun getCurrentPosition() = if (wanted >= 0) wanted else video.currentPosition
        override fun seekTo(pos: Int) = seek(pos)
        override fun isPlaying() = video.isPlaying
        override fun getBufferPercentage() = video.bufferPercentage
        override fun canPause() = true
        override fun canSeekBackward() = true
        override fun canSeekForward() = true
        override fun getAudioSessionId() = video.audioSessionId
    }

    private fun seek(pos: Int) {
        if (mp == null) return
        val d = video.duration
        val busy = wanted >= 0
        wanted = if (d > 0) pos.coerceIn(0, d) else maxOf(0, pos)
        if (!busy) runSeek()
    }

    private fun runSeek() {
        inFlight = wanted
        try {
            mp?.seekTo(inFlight.toLong(), MediaPlayer.SEEK_CLOSEST)
        } catch (e: IllegalStateException) {
            wanted = -1
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        video = findViewById(R.id.video)
        audioPanel = findViewById(R.id.audioPanel)
        art = findViewById(R.id.art)
        audioTitle = findViewById(R.id.audioTitle)
        audioSub = findViewById(R.id.audioSub)

        paths = intent.getStringArrayExtra(EXTRA_PATHS) ?: emptyArray()
        index = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, maxOf(0, paths.size - 1))

        controller = MediaController(this)
        controller.setAnchorView(findViewById(R.id.playerFrame))
        controller.setMediaPlayer(control)
        findViewById<View>(R.id.playerFrame).setOnClickListener {
            if (controller.isShowing) controller.hide() else controller.show(3000)
        }
        controller.setPrevNextListeners({ next() }, { prev() })
        video.setOnCompletionListener { if (index < paths.size - 1) next() }
        video.setOnErrorListener { _, _, _ ->
            Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
            true
        }
        if (paths.isNotEmpty()) play(index)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_EDIT, 0, R.string.pe_edit).setIcon(R.drawable.ic_edit).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val path = paths.getOrNull(index)
        menu.findItem(MENU_EDIT)?.isVisible = path != null && FileTypes.of(File(path).toEntry()) == FileTypes.VIDEO
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != MENU_EDIT) return super.onOptionsItemSelected(item)
        val path = paths.getOrNull(index) ?: return true
        startActivity(Intent(this, VideoEditorActivity::class.java).putExtra(VideoEditorActivity.EXTRA_PATH, path))
        return true
    }

    private fun next() {
        if (index < paths.size - 1) play(index + 1)
    }

    private fun prev() {
        if (index > 0) play(index - 1)
    }

    private fun play(i: Int) {
        index = i
        val f = File(paths[i])
        title = f.name
        invalidateOptionsMenu()
        val audio = FileTypes.of(f.toEntry()) == FileTypes.AUDIO
        audioPanel.visibility = if (audio) View.VISIBLE else View.GONE
        if (audio) showAudioInfo(f)
        mp = null
        wanted = -1
        resumeAt = 0
        playWhenReady = true
        video.setOnPreparedListener {
            mp = it
            wanted = -1
            it.setOnSeekCompleteListener { _ ->
                if (wanted >= 0 && wanted != inFlight) runSeek()
                else { wanted = -1 }
                Unit
            }
            if (resumeAt > 0) seek(resumeAt)
            resumeAt = 0
            if (playWhenReady) video.start()
            controller.isEnabled = true
            controller.show(3000)
        }
        video.setVideoPath(f.absolutePath)
    }

    private fun showAudioInfo(f: File) {
        audioTitle.text = f.name
        audioSub.text = ""
        art.setImageResource(R.drawable.ic_file)
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(f.absolutePath)
            val title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            if (!title.isNullOrBlank()) audioTitle.text = title
            audioSub.text = artist ?: ""
            val pic = mmr.embeddedPicture
            if (pic != null) art.setImageBitmap(BitmapFactory.decodeByteArray(pic, 0, pic.size))
        } catch (e: Exception) {
            // no metadata
        } finally {
            mmr.release()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onPause() {
        super.onPause()
        if (mp != null) {
            resumeAt = control.getCurrentPosition()
            playWhenReady = video.isPlaying
        }
        controller.hide()
        video.pause()
    }

    override fun onDestroy() {
        video.stopPlayback()
        super.onDestroy()
    }
}
