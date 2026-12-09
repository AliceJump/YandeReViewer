package com.alicejump.yandeviewer.sync

import android.content.Context
import android.util.Log
import com.alicejump.yandeviewer.network.RetrofitClient
import com.alicejump.yandeviewer.viewmodel.TagTypeCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "TagSyncer"

object TagSyncer {

    private val isSyncing = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val BATCH_WRITE_THRESHOLD = 1500

    fun launchSync(context: Context) {
        val appContext = context.applicationContext
        if (isSyncing.getAndSet(true)) {
            Log.d(TAG, "Already syncing, skip launch")
            return
        }

        scope.launch {
            try {
                TagTypeCache.awaitInitialized(appContext)
                val lastSavedId = TagTypeCache.getLastSyncedId(appContext)
                Log.d(TAG, "TagSync started, lastSavedId=$lastSavedId")

                var highestNewId: Long = lastSavedId
                var page = 1
                var syncCompletedSuccessfully = false

                val totalNewTags = mutableMapOf<String, Int>()
                var foundAnyNewTags = false

                while (true) {
                    val tagsFromApi = try {
                        RetrofitClient.api.getTagsByPage(page = page)
                    } catch (e: Exception) {
                        Log.e(TAG, "API error on page $page", e)
                        break
                    }

                    if (tagsFromApi.isEmpty()) {
                        syncCompletedSuccessfully = true
                        break
                    }

                    var newTagsFoundInPage = false
                    tagsFromApi.forEach { tag ->
                        if (tag.id > lastSavedId) {
                            newTagsFoundInPage = true
                            foundAnyNewTags = true
                            highestNewId = maxOf(highestNewId, tag.id.toLong())
                            totalNewTags[tag.name] = tag.type
                        }
                    }

                    val minIdInPage = tagsFromApi.minOfOrNull { it.id.toLong() }
                    val maxIdInPage = tagsFromApi.maxOfOrNull { it.id.toLong() }
                    if (!newTagsFoundInPage ||
                        (minIdInPage != null && minIdInPage <= lastSavedId) ||
                        (maxIdInPage != null && maxIdInPage <= lastSavedId)
                    ) {
                        syncCompletedSuccessfully = true
                        break
                    }

                    if (totalNewTags.size >= BATCH_WRITE_THRESHOLD) {
                        TagTypeCache.addTags(appContext, totalNewTags.toMap())
                        totalNewTags.clear()
                    }

                    page++
                    delay(120)
                }

                if (totalNewTags.isNotEmpty()) {
                    TagTypeCache.addTags(appContext, totalNewTags.toMap())
                }
                if (syncCompletedSuccessfully && foundAnyNewTags && highestNewId > lastSavedId) {
                    TagTypeCache.updateLastSyncedId(appContext, highestNewId)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Exception in sync", e)
            } finally {
                withContext(NonCancellable) {
                    TagTypeCache.flushNow(appContext)
                }
                isSyncing.set(false)
            }
        }
    }
}
