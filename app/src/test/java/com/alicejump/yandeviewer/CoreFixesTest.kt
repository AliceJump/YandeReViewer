package com.alicejump.yandeviewer

import com.alicejump.yandeviewer.data.BlacklistManager
import com.alicejump.yandeviewer.model.Post
import com.alicejump.yandeviewer.network.DynamicProxySelector
import com.alicejump.yandeviewer.network.NetworkSettings
import com.alicejump.yandeviewer.network.ProxyMode
import com.alicejump.yandeviewer.network.TrafficChannel
import com.alicejump.yandeviewer.tool.resolveImageExtensionAndMime
import com.alicejump.yandeviewer.utils.VersionUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI

class CoreFixesTest {

    @After
    fun tearDown() {
        BlacklistManager.clearForTesting()
    }

    @Test
    fun `directMedia routes API through configured proxy while forcing NO_PROXY for media CDN`() {
        val settings = NetworkSettings(
            mode = ProxyMode.HTTP,
            host = "127.0.0.1",
            port = 10809,
            directMedia = true
        ).validate()

        val apiSelector = DynamicProxySelector(
            channel = TrafficChannel.API,
            settingsProvider = { settings },
            systemFallback = null
        )
        val mediaSelector = DynamicProxySelector(
            channel = TrafficChannel.MEDIA,
            settingsProvider = { settings },
            systemFallback = null
        )

        val apiProxies = apiSelector.select(URI("https://yande.re/post.json"))
        val mediaProxies = mediaSelector.select(URI("https://files.yande.re/image/12345.png"))

        assertEquals(1, apiProxies.size)
        assertEquals(Proxy.Type.HTTP, apiProxies[0].type())
        assertEquals(10809, (apiProxies[0].address() as InetSocketAddress).port)

        assertEquals(listOf(Proxy.NO_PROXY), mediaProxies)
    }

    @Test
    fun `SOCKS5 proxy routes both API and media when directMedia is false`() {
        val settings = NetworkSettings(
            mode = ProxyMode.SOCKS5,
            host = "127.0.0.1",
            port = 10808,
            directMedia = false
        ).validate()

        val mediaSelector = DynamicProxySelector(
            channel = TrafficChannel.MEDIA,
            settingsProvider = { settings },
            systemFallback = null
        )

        val proxies = mediaSelector.select(URI("https://assets.yande.re/data/preview/1.jpg"))
        assertEquals(1, proxies.size)
        assertEquals(Proxy.Type.SOCKS, proxies[0].type())
        assertEquals(10808, (proxies[0].address() as InetSocketAddress).port)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `NetworkSettings validation rejects scheme or path inside host`() {
        NetworkSettings(
            mode = ProxyMode.HTTP,
            host = "http://127.0.0.1",
            port = 10809
        ).validate()
    }

    @Test(expected = IllegalArgumentException::class)
    fun `NetworkSettings validation rejects out of range port`() {
        NetworkSettings(
            mode = ProxyMode.SOCKS5,
            host = "127.0.0.1",
            port = 70000
        ).validate()
    }

    @Test
    fun `VersionUtils compares multi-digit semver segments numerically`() {
        assertTrue(VersionUtils.isNewerVersion("1.0.100", "1.0.57"))
        assertTrue(VersionUtils.isNewerVersion("v1.0.58", "1.0.57"))
        assertTrue(VersionUtils.isNewerVersion("1.1.0", "1.0.999"))
        assertFalse(VersionUtils.isNewerVersion("1.0.57", "1.0.100"))
        assertFalse(VersionUtils.isNewerVersion("v1.0.57", "1.0.57"))
    }

    @Test
    fun `BlacklistManager matches exact whitespace-delimited tags case-insensitively`() {
        BlacklistManager.add("Guro")
        BlacklistManager.add("  ai_generated  ")

        assertTrue(BlacklistManager.contains("guro"))
        assertTrue(BlacklistManager.isPostBlacklisted("hatsune_miku GURO highres"))
        assertTrue(BlacklistManager.isPostBlacklisted("1girl   ai_generated"))
        assertFalse(BlacklistManager.isPostBlacklisted("hatsune_miku guro_style"))
    }

    @Test
    fun `resolveImageExtensionAndMime preserves real PNG GIF WebP extensions`() {
        assertEquals("png" to "image/png", resolveImageExtensionAndMime("https://files.yande.re/image/abc/123.PNG?token=1"))
        assertEquals("gif" to "image/gif", resolveImageExtensionAndMime("https://files.yande.re/image/abc/123.gif"))
        assertEquals("webp" to "image/webp", resolveImageExtensionAndMime("https://files.yande.re/image/abc/123.webp#frag"))
        assertEquals("jpg" to "image/jpeg", resolveImageExtensionAndMime("https://files.yande.re/sample/abc/123.jpg"))
    }

    @Test
    fun `Post displayImageUrl prefers sample_url when present and falls back to file_url`() {
        val withSample = Post(
            id = 1L,
            preview_url = "https://assets.yande.re/p.jpg",
            file_url = "https://files.yande.re/orig.png",
            sample_url = "https://files.yande.re/sample.jpg",
            tags = "miku",
            source = null,
            width = 4000,
            height = 3000,
            rating = "s"
        )
        val withoutSample = withSample.copy(sample_url = null)

        assertEquals("https://files.yande.re/sample.jpg", withSample.displayImageUrl())
        assertEquals("https://files.yande.re/orig.png", withoutSample.displayImageUrl())
    }
}
