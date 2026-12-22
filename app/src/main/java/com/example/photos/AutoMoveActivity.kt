package com.example.photos

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.photos.databinding.ActivityAutoMoveBinding

/**
 * Auto-move screen: the phone camera → the chosen folder, a big switch, how many photos
 * were put away, the last ones, and what Android must allow.
 */
class AutoMoveActivity : ComponentActivity() {

    private lateinit var binding: ActivityAutoMoveBinding

    private val enabler = AutoMoveEnabler(this) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAutoMoveBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.backButton.setOnClickListener { finish() }
        binding.destinationBox.setOnClickListener { startActivity(Intent(this, FoldersActivity::class.java)) }
        binding.bigSwitch.setOnClickListener { if (binding.bigSwitch.isChecked) enabler.enable() else enabler.disable() }
        binding.switchCard.setOnClickListener {
            if (AutoMove.isEnabled(this)) enabler.disable() else enabler.enable()
        }
        binding.recentList.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
    }

    override fun onResume() {
        super.onResume()
        enabler.onResume()
    }

    private fun refresh() {
        val on = AutoMove.isEnabled(this)
        val destination = PhotoStorage.current(this)
        val name = PhotoStorage.name(destination)
        binding.destinationName.text = name
        binding.destinationEmoji.text = FoldersActivity.emojiFor(name)
        binding.bigSwitch.isChecked = on
        binding.stateText.text = getString(if (on) R.string.auto_move_state_on else R.string.auto_move_state_off, name)
        binding.flowCard.alpha = if (on) 1f else 0.55f
        animateArrow(on)

        val count = AutoMove.movedCount(this)
        binding.countText.text = count.toString()
        binding.countLabel.text = if (on) {
            resources.getQuantityString(R.plurals.auto_move_count_label, count, count)
        } else {
            getString(R.string.auto_move_count_off)
        }
        val last = AutoMove.lastMoveTime(this)
        binding.lastTimeText.visibility = if (last > 0) View.VISIBLE else View.GONE
        if (last > 0) {
            binding.lastTimeText.text = getString(
                R.string.auto_move_last_time,
                DateUtils.getRelativeTimeSpanString(last, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
            )
        }
        val recent = AutoMove.recent(this)
        binding.recentList.visibility = if (recent.isEmpty()) View.GONE else View.VISIBLE
        binding.recentList.adapter = RecentAdapter(recent)
        showPermissions()
    }

    /** The arrow slides gently while the option is on. */
    private fun animateArrow(on: Boolean) {
        val arrow = binding.arrow
        arrow.animate().cancel()
        arrow.translationX = 0f
        if (!on) return
        val d = 8 * resources.displayMetrics.density
        fun loop() {
            arrow.animate().translationX(d).setDuration(700).setInterpolator(AccelerateDecelerateInterpolator())
                .withEndAction {
                    arrow.animate().translationX(0f).setDuration(700).withEndAction {
                        if (AutoMove.isEnabled(this) && !isFinishing) loop()
                    }
                }
        }
        loop()
    }

    // --- Permissions checklist ---

    private fun showPermissions() {
        val list = binding.permissionList
        list.removeAllViews()
        addPermission(list, R.string.perm_read, R.string.perm_read_why, enabler.hasReadPermission()) { enabler.enable() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            addPermission(list, R.string.perm_all_files, R.string.perm_all_files_why, AutoMove.hasAllFilesAccess()) {
                enabler.openAllFilesAccessSettings()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            addPermission(list, R.string.perm_notifications, R.string.perm_notifications_why, enabler.hasNotifications()) {
                enabler.askNotifications()
            }
        }
    }

    private fun addPermission(list: LinearLayout, title: Int, why: Int, granted: Boolean, fix: () -> Unit) {
        val d = resources.displayMetrics.density
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
        }
        row.addView(TextView(this).apply {
            text = if (granted) "✅" else "⚠️"
            textSize = 20f
        })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            setText(title)
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 15f
        })
        texts.addView(TextView(this).apply {
            setText(why)
            setTextColor(0x99FFFFFF.toInt())
            textSize = 12f
        })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = (12 * d).toInt()
        })
        if (!granted) {
            row.addView(Button(this).apply {
                setText(R.string.gallery_allow)
                isAllCaps = false
                setOnClickListener { fix() }
            })
        }
        list.addView(row)
    }

    // --- Last files put away ---

    private inner class RecentAdapter(private val items: List<Uri>) : RecyclerView.Adapter<RecentAdapter.Holder>() {
        inner class Holder(val image: ImageView) : RecyclerView.ViewHolder(image)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val d = resources.displayMetrics.density
            val image = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(0xFF222222.toInt())
                layoutParams = RecyclerView.LayoutParams((76 * d).toInt(), (76 * d).toInt()).apply {
                    marginEnd = (6 * d).toInt()
                }
                clipToOutline = true
                background = getDrawable(R.drawable.recent_thumb)
            }
            return Holder(image)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.image.load(items[position]) { crossfade(true) }
            holder.image.setOnClickListener {
                runCatching {
                    val type = if (Gallery.isVideo(items[position])) "video/*" else "image/*"
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(items[position], type)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            }
        }
    }
}
