package com.alicejump.yandeviewer

import android.os.Bundle
import android.transition.Transition
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import coil.load
import coil.size.Precision
import com.github.chrisbanes.photoview.PhotoView
import java.util.concurrent.atomic.AtomicBoolean

class PhotoViewActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_photo_view)

        postponeEnterTransition()

        val photoView = findViewById<PhotoView>(R.id.photo_view)
        val fileUrl = intent.getStringExtra("file_url")
        val sampleUrl = intent.getStringExtra("sample_url")
        val previewUrl = intent.getStringExtra("preview_url")
        val transitionName = intent.getStringExtra("transition_name")

        if (fileUrl.isNullOrEmpty()) {
            startPostponedEnterTransition()
            Toast.makeText(this, R.string.image_url_not_found, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        ViewCompat.setTransitionName(photoView, transitionName)

        val transitionResumed = AtomicBoolean(false)
        val highResStarted = AtomicBoolean(false)

        fun resumeEnterTransitionOnce() {
            if (transitionResumed.compareAndSet(false, true) && !isFinishing && !isDestroyed) {
                startPostponedEnterTransition()
            }
        }

        fun loadHighResOnce(placeholderKey: String?) {
            if (!highResStarted.compareAndSet(false, true) || isFinishing || isDestroyed) return
            photoView.load(fileUrl) {
                allowHardware(false)
                size(4096, 4096)
                precision(Precision.INEXACT)
                if (!placeholderKey.isNullOrBlank()) {
                    placeholderMemoryCacheKey(placeholderKey)
                }
                error(android.R.drawable.ic_menu_close_clear_cancel)
                crossfade(true)
            }
        }

        val initialPreview = sampleUrl?.takeIf { it.isNotBlank() }
            ?: previewUrl?.takeIf { it.isNotBlank() }

        // Guard against missing/failed preview deadlocking postponed enter transition
        photoView.postDelayed({
            resumeEnterTransitionOnce()
            loadHighResOnce(initialPreview)
        }, 650L)

        if (initialPreview != null && initialPreview != fileUrl) {
            photoView.load(initialPreview) {
                allowHardware(false)
                size(2048, 2048)
                precision(Precision.INEXACT)
                error(android.R.drawable.ic_menu_close_clear_cancel)
                listener(
                    onSuccess = { _, _ -> resumeEnterTransitionOnce() },
                    onError = { _, _ ->
                        resumeEnterTransitionOnce()
                        loadHighResOnce(null)
                    }
                )
            }
        } else {
            resumeEnterTransitionOnce()
            loadHighResOnce(initialPreview)
        }

        window.sharedElementEnterTransition?.addListener(object : Transition.TransitionListener {
            override fun onTransitionEnd(transition: Transition) {
                transition.removeListener(this)
                loadHighResOnce(initialPreview)
            }

            override fun onTransitionCancel(transition: Transition) {
                transition.removeListener(this)
                loadHighResOnce(initialPreview)
            }

            override fun onTransitionStart(transition: Transition) {}
            override fun onTransitionPause(transition: Transition) {}
            override fun onTransitionResume(transition: Transition) {}
        })

        photoView.setOnPhotoTapListener { _, _, _ ->
            supportFinishAfterTransition()
        }
    }
}
