package com.example.photos

import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.load
import com.example.photos.databinding.ActivityPhotoBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One photo full screen; swipe left/right for the other photos of the same folder. */
class PhotoActivity : ComponentActivity() {

    companion object {
        const val EXTRA_BUCKET_ID = "bucket_id"
        const val EXTRA_POSITION = "position"
    }

    private lateinit var binding: ActivityPhotoBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPhotoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.backButton.setOnClickListener { finish() }

        val bucketId = intent.getLongExtra(EXTRA_BUCKET_ID, 0)
        val start = savedInstanceState?.getInt(EXTRA_POSITION) ?: intent.getIntExtra(EXTRA_POSITION, 0)

        lifecycleScope.launch {
            val photos = withContext(Dispatchers.IO) { Gallery.photos(this@PhotoActivity, bucketId) }
            if (photos.isEmpty()) {
                finish()
                return@launch
            }
            binding.pager.adapter = PagerAdapter(photos)
            binding.pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    binding.counter.text = "${position + 1} / ${photos.size}"
                }
            })
            binding.pager.setCurrentItem(start.coerceIn(0, photos.size - 1), false)
            binding.counter.text = "${binding.pager.currentItem + 1} / ${photos.size}"
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(EXTRA_POSITION, binding.pager.currentItem)
    }

    private class PagerAdapter(private val photos: List<Uri>) : RecyclerView.Adapter<PagerAdapter.Holder>() {
        class Holder(val image: ImageView) : RecyclerView.ViewHolder(image)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            ImageView(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
        )

        override fun getItemCount() = photos.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.image.load(photos[position])
        }
    }
}
