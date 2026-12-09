package com.alicejump.yandeviewer.viewmodel

import android.content.Context
import android.util.Log
import com.alicejump.yandeviewer.network.RetrofitClient
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "TagTypeCache"

object TagTypeCache {

    const val TAG_DICT_FILE = "tags_name_type.json"
    const val LAST_ID_FILE = "last_id.txt"

    private val _tagTypes = MutableStateFlow<Map<String, Int>>(emptyMap())
    val tagTypes = _tagTypes.asStateFlow()

    private val initStarted = AtomicBoolean(false)
    private val initDeferred = CompletableDeferred<Unit>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = Gson()
    private val mutex = Mutex()
    private val inFlightLookups = ConcurrentHashMap.newKeySet<String>()

    private val pending = mutableMapOf<String, Int>()
    private var lastWriteTime = 0L
    private const val WRITE_INTERVAL = 800L

    fun initialize(context: Context) {
        val appContext = context.applicationContext
        if (initStarted.getAndSet(true)) {
            return
        }
        scope.launch {
            try {
                mutex.withLock {
                    ensureAssetCopiedLocked(appContext)
                    loadFromFileLocked(appContext)
                }
                Log.d(TAG, "Initialization complete, loaded ${_tagTypes.value.size} tags")
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected error during TagTypeCache initialization", e)
            } finally {
                initDeferred.complete(Unit)
            }
        }
    }

    suspend fun awaitInitialized(context: Context) {
        initialize(context)
        initDeferred.await()
    }

    private fun readAssetLastId(context: Context): Long {
        return try {
            context.assets.open(LAST_ID_FILE).bufferedReader().use { it.readText().trim().toLongOrNull() ?: 0L }
        } catch (_: Exception) {
            0L
        }
    }

    private fun ensureAssetCopiedLocked(context: Context) {
        val targetTagFile = File(context.filesDir, TAG_DICT_FILE)
        val targetIdFile = File(context.filesDir, LAST_ID_FILE)
        val localLastId = if (targetIdFile.exists()) {
            runCatching { targetIdFile.readText().trim().toLongOrNull() ?: 0L }.getOrDefault(0L)
        } else {
            0L
        }
        val assetLastId = readAssetLastId(context)

        val shouldCopyFromAssets = !targetTagFile.exists() || targetTagFile.length() == 0L || assetLastId > localLastId
        if (!shouldCopyFromAssets) {
            Log.d(TAG, "Keeping local tag cache (localLastId=$localLastId >= assetLastId=$assetLastId)")
            return
        }

        try {
            val tempTagFile = File(context.filesDir, "$TAG_DICT_FILE.tmp")
            context.assets.open(TAG_DICT_FILE).use { input ->
                tempTagFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (!tempTagFile.renameTo(targetTagFile)) {
                tempTagFile.copyTo(targetTagFile, overwrite = true)
                tempTagFile.delete()
            }

            if (assetLastId > 0L || !targetIdFile.exists()) {
                runCatching {
                    context.assets.open(LAST_ID_FILE).use { input ->
                        targetIdFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                }
            }
            Log.d(TAG, "Copied bundled tag assets (assetLastId=$assetLastId, previousLocalId=$localLastId)")
        } catch (e: Exception) {
            Log.e(TAG, "Error copying bundled tag assets", e)
        }
    }

    private fun loadFromFileLocked(context: Context) {
        val tagDictFile = File(context.filesDir, TAG_DICT_FILE)
        if (!tagDictFile.exists()) {
            _tagTypes.value = emptyMap()
            return
        }
        try {
            val type = object : TypeToken<Map<String, Int>>() {}.type
            val loaded = tagDictFile.bufferedReader().use { reader ->
                gson.fromJson<Map<String, Int>>(reader, type)
            }
            _tagTypes.value = loaded ?: emptyMap()
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing tags file", e)
            _tagTypes.value = emptyMap()
        }
    }

    suspend fun getLastSyncedId(context: Context): Long {
        awaitInitialized(context)
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                File(context.filesDir, LAST_ID_FILE).run {
                    if (exists()) readText().trim().toLongOrNull() ?: 0L else 0L
                }
            }
        }
    }

    suspend fun updateLastSyncedId(context: Context, newId: Long) {
        awaitInitialized(context)
        withContext(Dispatchers.IO) {
            mutex.withLock {
                File(context.filesDir, LAST_ID_FILE).writeText(newId.toString())
            }
        }
    }

    fun flush(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            flushNow(appContext)
        }
    }

    suspend fun flushNow(context: Context) {
        awaitInitialized(context)
        mutex.withLock {
            if (pending.isEmpty()) return
            val merged = _tagTypes.value + pending
            _tagTypes.value = merged
            persistToFileLocked(context, merged)
            pending.clear()
            lastWriteTime = System.currentTimeMillis()
        }
    }

    suspend fun addTags(context: Context, newTags: Map<String, Int>) {
        if (newTags.isEmpty()) return
        awaitInitialized(context)

        mutex.withLock {
            pending.putAll(newTags)
            val now = System.currentTimeMillis()
            if (now - lastWriteTime < WRITE_INTERVAL) {
                _tagTypes.value = _tagTypes.value + newTags
                return
            }

            val merged = _tagTypes.value + pending
            _tagTypes.value = merged
            persistToFileLocked(context, merged)
            pending.clear()
            lastWriteTime = now
        }
    }

    fun prioritizeTags(context: Context, tags: Set<String>) {
        val appContext = context.applicationContext
        val tagsToFetch = tags.filter { tag ->
            tag.isNotBlank() && !_tagTypes.value.containsKey(tag) && inFlightLookups.add(tag)
        }
        if (tagsToFetch.isEmpty()) return

        scope.launch {
            awaitInitialized(appContext)
            tagsToFetch.forEach { tag ->
                try {
                    if (!_tagTypes.value.containsKey(tag)) {
                        fetchAndSaveTag(appContext, tag)
                    }
                } finally {
                    inFlightLookups.remove(tag)
                }
            }
        }
    }

    private suspend fun fetchAndSaveTag(context: Context, tag: String) {
        val resolvedType: Int? = try {
            val results = RetrofitClient.api.getTags(tag)
            results.find { it.name.equals(tag, ignoreCase = true) }?.type ?: 0
        } catch (e: Exception) {
            // Do not poison persistent tag cache with fake type 0 on transient offline/proxy errors
            Log.w(TAG, "Transient failure fetching tag type for '$tag': ${e.message}")
            null
        }
        if (resolvedType != null) {
            addTags(context, mapOf(tag to resolvedType))
        }
    }

    private suspend fun persistToFileLocked(context: Context, tags: Map<String, Int>) {
        withContext(Dispatchers.IO) {
            try {
                val targetFile = File(context.filesDir, TAG_DICT_FILE)
                val tempFile = File(context.filesDir, "$TAG_DICT_FILE.tmp")
                tempFile.bufferedWriter().use { writer ->
                    gson.toJson(tags, writer)
                }
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error persisting tags to file", e)
            }
        }
    }
}
