package com.filezy.app

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Bundle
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
    }

    private var paths: Array<String> = emptyArray()
    private var index = 0
    private lateinit var video: VideoView
    private lateinit var controller: MediaController
    private lateinit var audioPanel: View
    private lateinit var art: ImageView
    private lateinit var audioTitle: TextView
    private lateinit var audioSub: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.apply(this, Prefs(this))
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
        video.setMediaController(controller)
        controller.setPrevNextListeners({ next() }, { prev() })
        video.setOnCompletionListener { if (index < paths.size - 1) next() }
        video.setOnErrorListener { _, _, _ ->
            Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
            true
        }
        if (paths.isNotEmpty()) play(index)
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
        val audio = FileTypes.of(f.toEntry()) == FileTypes.AUDIO
        audioPanel.visibility = if (audio) View.VISIBLE else View.GONE
        if (audio) showAudioInfo(f)
        video.setVideoPath(f.absolutePath)
        video.setOnPreparedListener {
            it.start()
            controller.show(3000)
        }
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
        video.pause()
    }

    override fun onDestroy() {
        video.stopPlayback()
        super.onDestroy()
    }
}
