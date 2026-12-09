package com.alicejump.yandeviewer.utils

import android.content.Context
import coil.disk.DiskCache

object CacheManager {

    private const val MAX_SIZE = (250L * 1024L * 1024L) // 250MB managed atomically by Coil DiskCache LRU
    private const val CACHE_DIR_NAME = "image_cache"

    fun newDiskCache(context: Context): DiskCache {
        return DiskCache.Builder()
            .directory(context.cacheDir.resolve(CACHE_DIR_NAME))
            .maxSizeBytes(MAX_SIZE)
            .build()
    }
}
