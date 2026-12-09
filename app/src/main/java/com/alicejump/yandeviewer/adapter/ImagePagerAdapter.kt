package com.alicejump.yandeviewer.adapter

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import coil.load
import coil.size.Precision
import com.alicejump.yandeviewer.PhotoViewActivity
import com.alicejump.yandeviewer.R
import com.alicejump.yandeviewer.model.Post
import com.alicejump.yandeviewer.tool.downloadImage
import com.alicejump.yandeviewer.tool.resolveImageExtensionAndMime
import java.io.File
import kotlin.math.abs

class ImagePagerAdapter(private val posts: List<Post>) : RecyclerView.Adapter<ImagePagerAdapter.ImageViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ImageViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_image_pager, parent, false)
        return ImageViewHolder(view)
    }

    override fun onBindViewHolder(holder: ImageViewHolder, position: Int) {
        holder.bind(posts[position])
    }

    override fun getItemCount(): Int = posts.size

    class ImageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val imageView: ImageView = itemView.findViewById(R.id.pagerImageView)

        @SuppressLint("ClickableViewAccessibility")
        fun bind(post: Post) {
            val transitionName = "image_transition_${post.id}"
            imageView.transitionName = transitionName
            val displayUrl = post.displayImageUrl()

            imageView.load(displayUrl) {
                allowHardware(false)
                size(2048, 2048)
                precision(Precision.INEXACT)
                placeholderMemoryCacheKey(post.preview_url)
                error(android.R.drawable.ic_menu_close_clear_cancel)
                crossfade(true)
            }

            val handler = Handler(Looper.getMainLooper())
            var isDragging = false
            var downTime = 0L
            var startX = 0f
            var startY = 0f
            var isSwiping = false
            val dragTriggerDelayMillis = 1000L
            val minPressThresholdMillis = 15L

            val dragRunnable = Runnable {
                if (!isSwiping) {
                    isDragging = true
                    startDrag(imageView, post)
                }
            }

            imageView.setOnTouchListener { view, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downTime = System.currentTimeMillis()
                        startX = event.x
                        startY = event.y
                        isDragging = false
                        isSwiping = false
                        handler.postDelayed(dragRunnable, dragTriggerDelayMillis)
                        true
                    }

                    MotionEvent.ACTION_UP -> {
                        handler.removeCallbacks(dragRunnable)
                        if (!isDragging && !isSwiping) {
                            val pressDuration = System.currentTimeMillis() - downTime
                            when {
                                pressDuration < minPressThresholdMillis -> Unit
                                pressDuration < ViewConfiguration.getLongPressTimeout() -> {
                                    val context = itemView.context
                                    val intent = Intent(context, PhotoViewActivity::class.java).apply {
                                        putExtra("file_url", post.file_url)
                                        putExtra("sample_url", displayUrl)
                                        putExtra("preview_url", post.preview_url)
                                        putExtra("transition_name", transitionName)
                                    }
                                    val activity = context as? Activity
                                    if (activity != null) {
                                        val options = ActivityOptionsCompat.makeSceneTransitionAnimation(
                                            activity, imageView, transitionName
                                        )
                                        context.startActivity(intent, options.toBundle())
                                    } else {
                                        context.startActivity(intent)
                                    }
                                }
                                else -> {
                                    vibrateShort(view.context)
                                    downloadImage(view.context, post)
                                }
                            }
                        }
                        isDragging = false
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
                        if (abs(event.x - startX) > slop || abs(event.y - startY) > slop) {
                            isSwiping = true
                            handler.removeCallbacks(dragRunnable)
                        }
                        false
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        handler.removeCallbacks(dragRunnable)
                        isDragging = false
                        isSwiping = false
                        true
                    }

                    else -> false
                }
            }
        }

        private fun vibrateShort(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                manager.defaultVibrator.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(30)
                }
            }
        }

        @OptIn(ExperimentalCoilApi::class)
        private fun startDrag(view: View, post: Post) {
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            val context = view.context
            val diskCache = context.imageLoader.diskCache

            val (cachedSourceUrl, snapshot) = diskCache?.openSnapshot(post.file_url)?.let { post.file_url to it }
                ?: diskCache?.openSnapshot(post.displayImageUrl())?.let { post.displayImageUrl() to it }
                ?: run {
                    Toast.makeText(context, R.string.image_not_cached, Toast.LENGTH_SHORT).show()
                    return
                }

            val (ext, mimeType) = resolveImageExtensionAndMime(cachedSourceUrl)
            val tempFile = File(context.cacheDir, "dragged_post_${post.id}.$ext")
            snapshot.use { snap ->
                snap.data.toFile().copyTo(tempFile, overwrite = true)
            }

            val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", tempFile)
            val clipData = ClipData("Image from YandeReViewer", arrayOf(mimeType), ClipData.Item(uri))
            val dragShadowBuilder = View.DragShadowBuilder(view)
            val dragFlags = View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ
            ViewCompat.startDragAndDrop(view, clipData, dragShadowBuilder, null, dragFlags)
        }
    }
}
