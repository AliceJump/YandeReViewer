package com.alicejump.yandeviewer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.alicejump.yandeviewer.adapter.FavoriteTagAdapter
import com.alicejump.yandeviewer.adapter.FavoriteTagItem
import com.alicejump.yandeviewer.data.BlacklistManager
import com.alicejump.yandeviewer.data.DetailPostCache
import com.alicejump.yandeviewer.data.FavoriteTagsManager
import com.alicejump.yandeviewer.network.RetrofitClient
import com.alicejump.yandeviewer.utils.getArtistDisplayName
import com.alicejump.yandeviewer.viewmodel.ArtistCache
import com.alicejump.yandeviewer.viewmodel.TagTypeCache
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

class FavoriteTagsActivity : AppCompatActivity() {

    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: FavoriteTagAdapter
    private lateinit var filterChipGroup: ChipGroup

    private var currentItems = mutableListOf<FavoriteTagItem>()
    private var currentFilterType: Int = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BlacklistManager.initialize(this)
        setContentView(R.layout.activity_favorite_tags)

        val appBarLayout = findViewById<com.google.android.material.appbar.AppBarLayout>(R.id.appBarLayout)
        val toolbar: Toolbar? = appBarLayout?.findViewById(R.id.toolbar)
        toolbar?.let {
            setSupportActionBar(it)
            supportActionBar?.title = getString(R.string.favorite_tags)
            supportActionBar?.setDisplayHomeAsUpEnabled(true)
        }

        filterChipGroup = findViewById(R.id.filterChipGroup)
        setupFilterChips()

        recyclerView = findViewById(R.id.favoriteTagsRecyclerView)
        recyclerView.setHasFixedSize(true)

        adapter = FavoriteTagAdapter(
            onTagClick = { tag ->
                startActivity(Intent(this, MainActivity::class.java).apply {
                    putExtra(MainActivity.NEW_SEARCH_TAG, tag)
                })
            },
            onTagLongClick = { _, tag -> showTagContextMenu(tag) },
            onPostClick = { post, posts ->
                startActivity(Intent(this, DetailActivity::class.java).apply {
                    putExtra(DetailActivity.EXTRA_POSTS_CACHE_KEY, DetailPostCache.put(posts))
                    putExtra(DetailActivity.EXTRA_POST_ID, post.id)
                    putExtra("position", posts.indexOf(post))
                })
            }
        )
        recyclerView.adapter = adapter

        lifecycleScope.launch {
            BlacklistManager.blacklistFlow.collectLatest {
                applyFilter()
            }
        }

        loadFavoriteTags()
    }

    private fun setupFilterChips() {
        val filters = listOf(
            getString(R.string.filter_all) to -1,
            getString(R.string.filter_artist) to 1,
            getString(R.string.filter_copyright) to 3,
            getString(R.string.filter_character) to 4
        )

        filters.forEachIndexed { index, (label, typeCode) ->
            val chip = Chip(this).apply {
                text = label
                isCheckable = true
                isChecked = (index == 0)
                setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) {
                        currentFilterType = typeCode
                        applyFilter()
                    }
                }
            }
            filterChipGroup.addView(chip)
        }
    }

    private fun applyFilter() {
        val allTagTypes = TagTypeCache.tagTypes.value
        val activeBlacklist = BlacklistManager.getAll()
        val snapshot = synchronized(currentItems) { currentItems.toList() }
        val filtered = snapshot
            .filter { item ->
                !BlacklistManager.contains(item.tag) &&
                    (currentFilterType == -1 || (allTagTypes[item.tag] ?: -1) == currentFilterType)
            }
            .map { item ->
                if (activeBlacklist.isEmpty()) item
                else item.copy(
                    previewPosts = item.previewPosts.filter { post ->
                        !BlacklistManager.isPostBlacklisted(post.tags, activeBlacklist)
                    }
                )
            }
        adapter.submitList(filtered)
    }

    private fun loadFavoriteTags() {
        lifecycleScope.launch {
            val favoriteTags = withContext(Dispatchers.IO) {
                FavoriteTagsManager.getAllTags(this@FavoriteTagsActivity)
            }

            if (favoriteTags.isEmpty()) {
                adapter.submitList(emptyList())
                Toast.makeText(this@FavoriteTagsActivity, R.string.no_favorite_tags_yet, Toast.LENGTH_SHORT).show()
                return@launch
            }

            synchronized(currentItems) {
                currentItems = favoriteTags.map {
                    FavoriteTagItem(it, it, emptyList(), isLoading = true)
                }.toMutableList()
            }
            applyFilter()
            startAsyncEnhancementAndLoading()
        }
    }

    private fun startAsyncEnhancementAndLoading() {
        lifecycleScope.launch {
            val updatedIndices = ConcurrentHashMap.newKeySet<Int>()
            val allTagTypes = TagTypeCache.tagTypes.value
            val itemsSnapshot = synchronized(currentItems) { currentItems.toList() }

            itemsSnapshot.forEachIndexed { index, item ->
                launch(Dispatchers.Default) {
                    val type = allTagTypes[item.tag] ?: -1
                    val displayName = if (type == 1) {
                        val artistId = ArtistCache.getArtistId(item.tag)
                        val artist = artistId?.let { ArtistCache.getArtist(it) }
                        artist?.let { getArtistDisplayName(it) } ?: item.tag
                    } else {
                        item.tag
                    }

                    val posts = try {
                        RetrofitClient.api.getPosts(tags = item.tag, limit = 10, page = 1)
                            .filter { !BlacklistManager.isPostBlacklisted(it.tags) }
                    } catch (_: Exception) {
                        emptyList()
                    }

                    synchronized(currentItems) {
                        if (index in currentItems.indices) {
                            currentItems[index] = currentItems[index].copy(
                                displayName = displayName,
                                previewPosts = posts,
                                isLoading = false
                            )
                        }
                    }
                    updatedIndices.add(index)
                }
            }

            while (true) {
                if (updatedIndices.isNotEmpty()) {
                    updatedIndices.clear()
                    withContext(Dispatchers.Main) {
                        applyFilter()
                    }
                }
                val done = synchronized(currentItems) { currentItems.none { it.isLoading } }
                if (done && updatedIndices.isEmpty()) break
                delay(300)
            }
        }
    }

    private fun showTagContextMenu(tagName: String) {
        val options = arrayOf(getString(R.string.copy_tag), getString(R.string.remove_favorite_tag))
        AlertDialog.Builder(this)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("tag", tagName))
                        Toast.makeText(this, R.string.tag_copied_to_clipboard, Toast.LENGTH_SHORT).show()
                    }
                    1 -> {
                        FavoriteTagsManager.removeFavoriteTag(this, tagName)
                        loadFavoriteTags()
                    }
                }
            }.show()
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }
}
