package com.protube.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.protube.app.databinding.ItemVideoBinding
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

class VideoAdapter(private val onClick: (StreamInfoItem) -> Unit) :
    ListAdapter<StreamInfoItem, VideoAdapter.VH>(DIFF) {

    class VH(val b: ItemVideoBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemVideoBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        val b = holder.b
        b.title.text = item.name
        b.meta.text = listOf(item.uploaderName ?: "", Fmt.views(item.viewCount))
            .filter { it.isNotBlank() }.joinToString(" • ")

        val live = item.streamType == StreamType.LIVE_STREAM
        if (live || item.duration >= 0) {
            b.duration.visibility = View.VISIBLE
            b.duration.text = if (live) "LIVE" else Fmt.duration(item.duration)
        } else {
            b.duration.visibility = View.GONE
        }

        val thumb = item.thumbnails.maxByOrNull { it.height }?.url
        b.thumb.load(thumb) { crossfade(true) }
        b.root.setOnClickListener { onClick(item) }
    }

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<StreamInfoItem>() {
            override fun areItemsTheSame(a: StreamInfoItem, b: StreamInfoItem) = a.url == b.url
            override fun areContentsTheSame(a: StreamInfoItem, b: StreamInfoItem) =
                a.url == b.url && a.name == b.name
        }
    }
}
