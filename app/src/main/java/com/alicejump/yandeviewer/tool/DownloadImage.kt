package com.alicejump.yandeviewer.tool

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.net.toUri
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import com.alicejump.yandeviewer.R
import com.alicejump.yandeviewer.model.Post
import com.alicejump.yandeviewer.network.NetworkClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException
import java.io.OutputStream

private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

fun resolveImageExtensionAndMime(url: String): Pair<String, String> {
    val cleanPath = url.substringBefore('?').substringBefore('#')
    val rawExt = cleanPath.substringAfterLast('.', "jpg").lowercase()
    return when (rawExt) {
        "png" -> "png" to "image/png"
        "gif" -> "gif" to "image/gif"
        "webp" -> "webp" to "image/webp"
        "jpeg" -> "jpeg" to "image/jpeg"
        else -> "jpg" to "image/jpeg"
    }
}

@OptIn(ExperimentalCoilApi::class)
private fun writePostBytes(context: Context, url: String, output: OutputStream) {
    val diskCache = context.imageLoader.diskCache
    val snapshot = diskCache?.openSnapshot(url)
    if (snapshot != null) {
        snapshot.use { snap ->
            snap.data.toFile().inputStream().use { input ->
                input.copyTo(output)
            }
        }
        return
    }

    val request = Request.Builder().url(url).get().build()
    NetworkClient.mediaClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
            throw IOException("HTTP ${response.code}")
        }
        val body = response.body ?: throw IOException("Empty response body")
        body.byteStream().use { input ->
            input.copyTo(output)
        }
    }
}

fun downloadImage(context: Context, post: Post, showToast: Boolean = true) {
    val appContext = context.applicationContext
    val appFolder = appContext.getString(R.string.app_name)
    val (extension, mimeType) = resolveImageExtensionAndMime(post.file_url)
    val fileName = "yande.re_${post.id}.$extension".replace("[^a-zA-Z0-9._-]".toRegex(), "_")

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        if (showToast) {
            Toast.makeText(context, R.string.started_downloading, Toast.LENGTH_SHORT).show()
        }
        downloadScope.launch {
            val resolver = appContext.contentResolver
            var uri: Uri? = null
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$appFolder")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }

                uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException("Unable to create MediaStore entry")

                resolver.openOutputStream(uri)?.use { output ->
                    writePostBytes(appContext, post.file_url, output)
                } ?: throw IOException("Unable to open output stream")

                val publishValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, publishValues, null, null)

                if (showToast) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(appContext, R.string.download_completed, Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                uri?.let { runCatching { resolver.delete(it, null, null) } }
                if (showToast) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            appContext,
                            appContext.getString(R.string.download_failed, e.message ?: "IO error"),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    } else {
        val downloadManager = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val request = DownloadManager.Request(post.file_url.toUri())
            .setTitle(appContext.getString(R.string.downloading_post, post.id))
            .setDescription(post.tags)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS,
                "$appFolder/$fileName"
            )
        downloadManager.enqueue(request)
        if (showToast) {
            Toast.makeText(context, R.string.started_downloading, Toast.LENGTH_SHORT).show()
        }
    }
}
