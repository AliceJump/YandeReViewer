package com.alicejump.yandeviewer.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object BlacklistManager {
    private const val PREFS_NAME = "blacklist_prefs"
    private const val KEY_TAGS = "tags"

    private var appContext: Context? = null
    private val _blacklist = MutableStateFlow<Set<String>>(emptySet())
    val blacklistFlow: StateFlow<Set<String>> = _blacklist.asStateFlow()

    fun normalizeTag(tag: String): String = tag.trim().lowercase()

    @Synchronized
    fun initialize(context: Context) {
        val app = context.applicationContext
        appContext = app
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = prefs.getStringSet(KEY_TAGS, emptySet()).orEmpty()
            .map(::normalizeTag)
            .filter { it.isNotEmpty() }
            .toSet()
        _blacklist.value = stored
    }

    @Synchronized
    fun add(tag: String, context: Context? = null) {
        if (context != null && appContext == null) initialize(context)
        val normalized = normalizeTag(tag)
        if (normalized.isEmpty()) return
        val updated = _blacklist.value + normalized
        if (updated != _blacklist.value) {
            _blacklist.value = updated
            persist(updated)
        }
    }

    @Synchronized
    fun remove(tag: String, context: Context? = null) {
        if (context != null && appContext == null) initialize(context)
        val normalized = normalizeTag(tag)
        val updated = _blacklist.value - normalized - tag.trim()
        if (updated != _blacklist.value) {
            _blacklist.value = updated
            persist(updated)
        }
    }

    @Synchronized
    internal fun clearForTesting() {
        _blacklist.value = emptySet()
    }

    fun getAll(): Set<String> = _blacklist.value

    fun contains(tag: String): Boolean = _blacklist.value.contains(normalizeTag(tag))

    fun isPostBlacklisted(postTags: String, activeBlacklist: Set<String> = _blacklist.value): Boolean {
        if (activeBlacklist.isEmpty() || postTags.isBlank()) return false
        return postTags.trim()
            .split(Regex("\\s+"))
            .any { token -> token.isNotEmpty() && normalizeTag(token) in activeBlacklist }
    }

    private fun persist(tags: Set<String>) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putStringSet(KEY_TAGS, HashSet(tags))
        }
    }
}
