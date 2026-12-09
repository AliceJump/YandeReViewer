package com.alicejump.yandeviewer

import android.app.Application
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.memory.MemoryCache
import com.alicejump.yandeviewer.data.BlacklistManager
import com.alicejump.yandeviewer.network.NetworkClient
import com.alicejump.yandeviewer.network.NetworkSettingsManager
import com.alicejump.yandeviewer.sync.TagSyncer
import com.alicejump.yandeviewer.utils.CacheManager
import com.alicejump.yandeviewer.viewmodel.TagTypeCache
import com.google.android.material.color.DynamicColors

class MyApplication : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)

        NetworkSettingsManager.initialize(this)
        BlacklistManager.initialize(this)

        // Single mutex-guarded initialization before background tag synchronization
        TagTypeCache.initialize(this)
        TagSyncer.launchSync(this)
    }

    override fun onTerminate() {
        super.onTerminate()
        TagTypeCache.flush(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            TagTypeCache.flush(this)
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient { NetworkClient.mediaClient }
            .components {
                if (Build.VERSION.SDK_INT >= 28) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                CacheManager.newDiskCache(this)
            }
            .respectCacheHeaders(false)
            .build()
    }
}
