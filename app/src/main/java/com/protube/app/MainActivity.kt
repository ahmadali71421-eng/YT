package com.protube.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.protube.app.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding

    private val adapter = VideoAdapter { item ->
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra("url", item.url)
                .putExtra("title", item.name)
        )
    }

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter

        b.search.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                search(v.text.toString())
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(v.windowToken, 0)
                true
            } else false
        }

        if (Build.VERSION.SDK_INT >= 33) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        search("trending videos")
    }

    private fun search(query: String) {
        if (query.isBlank()) return
        b.progress.visibility = View.VISIBLE
        b.status.visibility = View.GONE
        lifecycleScope.launch {
            try {
                val items = withContext(Dispatchers.IO) {
                    val yt = ServiceList.YouTube
                    val qh = yt.searchQHFactory.fromQuery(
                        query, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), ""
                    )
                    SearchInfo.getInfo(yt, qh).relatedItems.filterIsInstance<StreamInfoItem>()
                }
                adapter.submitList(items)
                if (items.isEmpty()) showStatus("Koi result nahi mila")
            } catch (e: Exception) {
                showStatus("Error: ${e.message}")
            }
            b.progress.visibility = View.GONE
        }
    }

    private fun showStatus(msg: String) {
        b.status.text = msg
        b.status.visibility = View.VISIBLE
    }
}
