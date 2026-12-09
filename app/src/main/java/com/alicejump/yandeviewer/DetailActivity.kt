package com.alicejump.yandeviewer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.util.Patterns
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.alicejump.yandeviewer.adapter.ImagePagerAdapter
import com.alicejump.yandeviewer.data.BlacklistManager
import com.alicejump.yandeviewer.data.BrowsingHistoryManager
import com.alicejump.yandeviewer.data.DetailPostCache
import com.alicejump.yandeviewer.data.FavoriteTagsManager
import com.alicejump.yandeviewer.data.FavoritesManager
import com.alicejump.yandeviewer.model.Post
import com.alicejump.yandeviewer.utils.getArtistDisplayName
import com.alicejump.yandeviewer.viewmodel.ArtistCache
import com.alicejump.yandeviewer.viewmodel.TagTypeCache
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class DetailActivity : AppCompatActivity() {

    private lateinit var viewPager: ViewPager2
    private lateinit var imagePagerAdapter: ImagePagerAdapter
    private lateinit var menuFab: FloatingActionButton
    private lateinit var internalFab: FloatingActionButton
    private lateinit var sourceFab: FloatingActionButton
    private lateinit var favoriteFab: FloatingActionButton
    private var isExpanded = false
    private var currentSource: String? = null

    companion object {
        private const val TAG = "DetailActivity"
        const val FAB_DRAWER_DISTANCE = 300f
        const val FAB_ANIMATION_DURATION = 300L
        const val EXTRA_POSTS_CACHE_KEY = "posts_cache_key"
        const val EXTRA_POST_ID = "post_id"
    }

    private lateinit var artistLabel: TextView
    private lateinit var copyrightLabel: TextView
    private lateinit var characterLabel: TextView
    private lateinit var generalLabel: TextView
    private lateinit var dividerArtist: View
    private lateinit var dividerCopyright: View
    private lateinit var dividerCharacter: View

    private lateinit var artistTagsContainer: ChipGroup
    private lateinit var copyrightTagsContainer: ChipGroup
    private lateinit var characterTagsContainer: ChipGroup
    private lateinit var generalTagsContainer: ChipGroup

    private var firstVisiblePosition: Int = -1
    private var lastVisiblePosition: Int = -1

    private var ratingSState: Boolean = false
    private var ratingQState: Boolean = false
    private var ratingEState: Boolean = false
    private var gridSpanCount: Int = 2

    private fun createSnapshotView(source: View): View {
        val bitmap = createBitmap(source.width.coerceAtLeast(1), source.height.coerceAtLeast(1))
        val canvas = Canvas(bitmap)
        source.draw(canvas)

        return ImageView(this).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
    }

    private fun addToOverlay(source: View): View {
        val decorView = window.decorView as ViewGroup
        val snapshot = createSnapshotView(source)

        val location = IntArray(2)
        source.getLocationOnScreen(location)

        val params = FrameLayout.LayoutParams(
            source.width,
            source.height
        ).apply {
            leftMargin = location[0]
            topMargin = location[1]
        }

        decorView.addView(snapshot, params)
        return snapshot
    }

    private fun hideDrawerFab(fab: FloatingActionButton) {
        fab.animate().cancel()
        fab.translationY = 0f
        fab.alpha = 0f
        fab.visibility = View.GONE
    }

    private fun showDrawerFab(fab: FloatingActionButton, slot: Int, animate: Boolean) {
        fab.animate().cancel()
        fab.visibility = View.VISIBLE

        val targetTranslationY = -FAB_DRAWER_DISTANCE * slot
        if (animate) {
            fab.animate()
                .translationY(targetTranslationY)
                .alpha(1f)
                .setDuration(FAB_ANIMATION_DURATION)
                .withEndAction { }
                .start()
        } else {
            fab.translationY = targetTranslationY
            fab.alpha = 1f
        }
    }

    private fun collapseDrawerFab(fab: FloatingActionButton) {
        fab.animate().cancel()
        if (fab.visibility != View.VISIBLE) {
            hideDrawerFab(fab)
            return
        }

        fab.animate()
            .translationY(0f)
            .alpha(0f)
            .setDuration(FAB_ANIMATION_DURATION)
            .withEndAction { fab.visibility = View.GONE }
            .start()
    }

    private fun syncFabDrawerState() {
        if (!isExpanded) {
            hideDrawerFab(sourceFab)
            hideDrawerFab(internalFab)
            return
        }

        var slot = 1
        if (currentSource != null) {
            showDrawerFab(sourceFab, slot, animate = false)
            slot++
        } else {
            hideDrawerFab(sourceFab)
        }
        showDrawerFab(internalFab, slot, animate = false)
    }

    private fun toggleFabDrawer() {
        if (!isExpanded) {
            isExpanded = true
            var slot = 1
            if (currentSource != null) {
                showDrawerFab(sourceFab, slot, animate = true)
                slot++
            } else {
                hideDrawerFab(sourceFab)
            }
            showDrawerFab(internalFab, slot, animate = true)
        } else {
            isExpanded = false
            collapseDrawerFab(sourceFab)
            collapseDrawerFab(internalFab)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BlacklistManager.initialize(this)
        setContentView(R.layout.activity_detail)
        internalFab = findViewById(R.id.fab_internal)
        menuFab = findViewById(R.id.fab_menu)
        sourceFab = findViewById(R.id.fab_source)
        favoriteFab = findViewById(R.id.fab_favorite)
        syncFabDrawerState()

        menuFab.setOnClickListener {
            toggleFabDrawer()
        }
        postponeEnterTransition()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val currentPosition = viewPager.currentItem
                val isOnScreen = currentPosition in firstVisiblePosition..lastVisiblePosition

                val resultIntent = Intent().apply {
                    putExtra("position", currentPosition)
                }
                setResult(RESULT_OK, resultIntent)

                if (isOnScreen) {
                    finishAfterTransition()
                    return
                }

                val recyclerView = viewPager.getChildAt(0) as? RecyclerView
                val viewHolder =
                    recyclerView?.findViewHolderForAdapterPosition(currentPosition)
                        as? ImagePagerAdapter.ImageViewHolder

                val imageView = viewHolder
                    ?.itemView
                    ?.findViewById<View>(R.id.pagerImageView)

                if (imageView == null || imageView.width <= 0 || imageView.height <= 0) {
                    finish()
                    return
                }

                val isAbove = currentPosition < firstVisiblePosition
                val currentColumn = currentPosition % gridSpanCount
                val isLeft = currentColumn < (gridSpanCount / 2)

                if (isAbove) {
                    imageView.pivotX = if (isLeft) 0f else imageView.width.toFloat()
                    imageView.pivotY = 0f
                    @Suppress("DEPRECATION")
                    imageView.animate()
                        .scaleX(0f)
                        .scaleY(0f)
                        .alpha(0f)
                        .setDuration(300)
                        .withEndAction {
                            finish()
                            overridePendingTransition(0, 0)
                        }
                        .start()
                } else {
                    val decorView = window.decorView as ViewGroup
                    val snapshot = addToOverlay(imageView)
                    imageView.alpha = 0f

                    val screenWidth = resources.displayMetrics.widthPixels.toFloat()
                    val screenHeight = resources.displayMetrics.heightPixels.toFloat()
                    val targetX = if (isLeft) -screenWidth else screenWidth
                    @Suppress("DEPRECATION")
                    snapshot.animate()
                        .translationX(targetX)
                        .translationY(screenHeight)
                        .scaleX(0f)
                        .scaleY(0f)
                        .alpha(0f)
                        .setDuration(300)
                        .withEndAction {
                            decorView.removeView(snapshot)
                            finish()
                            overridePendingTransition(0, 0)
                        }
                        .start()
                }
            }
        })

        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        viewPager = findViewById(R.id.viewPager)
        artistLabel = findViewById(R.id.artist_label)
        copyrightLabel = findViewById(R.id.copyright_label)
        characterLabel = findViewById(R.id.character_label)
        generalLabel = findViewById(R.id.general_label)

        artistTagsContainer = findViewById(R.id.artist_tags_container)
        copyrightTagsContainer = findViewById(R.id.copyright_tags_container)
        characterTagsContainer = findViewById(R.id.character_tags_container)
        generalTagsContainer = findViewById(R.id.general_tags_container)
        dividerArtist = findViewById(R.id.divider_artist)
        dividerCopyright = findViewById(R.id.divider_copyright)
        dividerCharacter = findViewById(R.id.divider_character)

        val posts = DetailPostCache.get(intent.getStringExtra(EXTRA_POSTS_CACHE_KEY))
        val position = intent.getIntExtra("position", 0)
        val postId = intent.getLongExtra(EXTRA_POST_ID, -1L)
        firstVisiblePosition = intent.getIntExtra("first_visible_position", -1)
        lastVisiblePosition = intent.getIntExtra("last_visible_position", -1)
        gridSpanCount = intent.getIntExtra("grid_span_count", 2).coerceAtLeast(1)
        val transitionName = intent.getStringExtra("transition_name")

        ratingSState = intent.getBooleanExtra(MainActivity.EXTRA_RATING_S, false)
        ratingQState = intent.getBooleanExtra(MainActivity.EXTRA_RATING_Q, false)
        ratingEState = intent.getBooleanExtra(MainActivity.EXTRA_RATING_E, false)

        if (posts.isNullOrEmpty()) {
            Log.w(TAG, "Detail posts cache miss or empty.")
            startPostponedEnterTransition()
            Toast.makeText(this, R.string.detail_posts_not_found, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val maxValidPosition = posts.size - 1
        val positionById = if (postId >= 0L) posts.indexOfFirst { it.id == postId } else -1
        val initialPosition = if (positionById >= 0) positionById else position
        val safeInitialPosition = initialPosition.coerceIn(0, maxValidPosition)

        imagePagerAdapter = ImagePagerAdapter(posts)
        viewPager.adapter = imagePagerAdapter
        viewPager.orientation =
            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                ViewPager2.ORIENTATION_VERTICAL
            } else {
                ViewPager2.ORIENTATION_HORIZONTAL
            }
        viewPager.transitionName = transitionName

        favoriteFab.setOnClickListener {
            val currentPost = posts.getOrNull(viewPager.currentItem) ?: return@setOnClickListener
            if (FavoritesManager.isFavorite(this, currentPost.id)) {
                FavoritesManager.removeFavorite(this, currentPost.id)
                Toast.makeText(this, R.string.post_unfavorited, Toast.LENGTH_SHORT).show()
            } else {
                FavoritesManager.addFavorite(this, currentPost)
                Toast.makeText(this, R.string.post_favorite, Toast.LENGTH_SHORT).show()
            }
            updateFavoriteButton(currentPost)
        }

        internalFab.setOnClickListener {
            val post = posts.getOrNull(viewPager.currentItem) ?: return@setOnClickListener
            val url = "https://yande.re/post/show/${post.id}"
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
            }.onFailure {
                copyToClipboard("Post URL", url, getString(R.string.post_link_copied))
            }
        }
        internalFab.setOnLongClickListener {
            val post = posts.getOrNull(viewPager.currentItem) ?: return@setOnLongClickListener true
            val url = "https://yande.re/post/show/${post.id}"
            copyToClipboard("Post URL", url, getString(R.string.post_link_copied))
            true
        }

        lifecycleScope.launch {
            TagTypeCache.tagTypes.collectLatest {
                updateUiForPosition(viewPager.currentItem, posts)
            }
        }

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                updateUiForPosition(position, posts)
            }
        })

        viewPager.setCurrentItem(safeInitialPosition, false)
        updateUiForPosition(safeInitialPosition, posts)

        viewPager.post { startPostponedEnterTransition() }
    }

    private fun updateFavoriteButton(post: Post) {
        if (FavoritesManager.isFavorite(this, post.id)) {
            favoriteFab.setImageResource(R.drawable.ic_star_filled_24)
        } else {
            favoriteFab.setImageResource(R.drawable.ic_star_outline_24)
        }
    }

    private fun updateUiForPosition(position: Int, posts: List<Post>) {
        if (position !in posts.indices) return
        val currentPost = posts[position]
        val tagsToFetch = currentPost.tags.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .toSet()

        BrowsingHistoryManager.recordView(this, currentPost)
        setupTags(tagsToFetch, TagTypeCache.tagTypes.value)
        setupSourceButton(currentPost)
        updateFavoriteButton(currentPost)

        if (tagsToFetch.isNotEmpty()) {
            TagTypeCache.prioritizeTags(this, tagsToFetch)
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun convertPixivImageUrlToArtwork(url: String): String? {
        val patterns = listOf(
            Regex("""pixiv[./].*?[?&]illust_id=(\d+)""", RegexOption.IGNORE_CASE),
            Regex("""pixiv[./].*?/artworks/(\d+)""", RegexOption.IGNORE_CASE),
            Regex("""pixiv[./].*?/i/(\d+)""", RegexOption.IGNORE_CASE),
            Regex("""pximg\.net/.*/(\d+)_p\d+""", RegexOption.IGNORE_CASE)
        )
        for (pattern in patterns) {
            val match = pattern.find(url)
            if (match != null) {
                return "https://www.pixiv.net/artworks/${match.groupValues[1]}"
            }
        }
        return null
    }

    private fun normalizeSourceUrl(source: String): String {
        var url = source.trim()
        convertPixivImageUrlToArtwork(url)?.let { url = it }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://$url"
        }
        return url
    }

    private fun openSource(source: String) {
        val url = normalizeSourceUrl(source)
        if (Patterns.WEB_URL.matcher(url).matches()) {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
            }.onFailure {
                copyToClipboard("source", source, getString(R.string.source_copied_to_clipboard))
            }
        } else {
            copyToClipboard("source", source, getString(R.string.source_copied_to_clipboard))
        }
    }

    private fun setupSourceButton(currentPost: Post) {
        val hadSource = currentSource != null
        currentSource = currentPost.source?.trim()?.takeIf { it.isNotEmpty() }

        sourceFab.isEnabled = currentSource != null
        sourceFab.setOnClickListener(currentSource?.let { source ->
            View.OnClickListener { openSource(source) }
        })

        sourceFab.setOnLongClickListener {
            val source = currentSource ?: return@setOnLongClickListener true
            copyToClipboard(
                "Source URL",
                normalizeSourceUrl(source),
                getString(R.string.source_link_copied)
            )
            true
        }

        if (!isExpanded || hadSource != (currentSource != null)) {
            syncFabDrawerState()
        }
    }

    private fun setupTags(currentPostTags: Set<String>, allTagTypes: Map<String, Int>) {
        artistTagsContainer.removeAllViews()
        copyrightTagsContainer.removeAllViews()
        characterTagsContainer.removeAllViews()
        generalTagsContainer.removeAllViews()

        currentPostTags.forEach { tag ->
            val type = allTagTypes[tag] ?: -1

            val displayName = if (type == 1) {
                val artistId = ArtistCache.getArtistId(tag)
                val artist = artistId?.let { ArtistCache.getArtist(it) }
                artist?.let { getArtistDisplayName(it) } ?: tag
            } else {
                tag
            }

            val isFavorited = FavoriteTagsManager.isFavorite(this, tag)
            val chip = Chip(this).apply {
                text = displayName
                isClickable = true
                isFocusable = true
                if (isFavorited) {
                    chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#FBC02D"))
                    setTextColor(Color.WHITE)
                }
            }

            chip.setOnClickListener {
                val intent = Intent(this@DetailActivity, MainActivity::class.java).apply {
                    putExtra(MainActivity.NEW_SEARCH_TAG, tag)
                    putExtra(MainActivity.EXTRA_RATING_S, ratingSState)
                    putExtra(MainActivity.EXTRA_RATING_Q, ratingQState)
                    putExtra(MainActivity.EXTRA_RATING_E, ratingEState)
                }
                startActivity(intent)
            }

            chip.setOnLongClickListener {
                val alreadyFavorited = FavoriteTagsManager.isFavorite(this, tag)
                val favoriteLabel = if (alreadyFavorited) {
                    getString(R.string.remove_favorite_tag)
                } else {
                    getString(R.string.favorite_tag)
                }

                val options = arrayOf(
                    getString(R.string.copy_tag),
                    getString(R.string.add_to_blacklist),
                    favoriteLabel
                )

                AlertDialog.Builder(this)
                    .setItems(options) { _, which ->
                        when (which) {
                            0 -> copyToClipboard("tag", tag, getString(R.string.tag_copied_to_clipboard))
                            1 -> {
                                BlacklistManager.add(tag, this)
                                Toast.makeText(
                                    this,
                                    getString(R.string.tag_added_to_blacklist, tag),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            2 -> {
                                if (alreadyFavorited) {
                                    FavoriteTagsManager.removeFavoriteTag(this, tag)
                                    Toast.makeText(
                                        this,
                                        getString(R.string.removed_from_favorites_with_tag_name, tag),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    FavoriteTagsManager.addFavoriteTag(this, tag)
                                    Toast.makeText(
                                        this,
                                        getString(R.string.tag_favorited, tag),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                setupTags(currentPostTags, allTagTypes)
                            }
                        }
                    }
                    .show()

                true
            }

            when (type) {
                1 -> artistTagsContainer.addView(chip)
                3 -> copyrightTagsContainer.addView(chip)
                4 -> characterTagsContainer.addView(chip)
                else -> generalTagsContainer.addView(chip)
            }
        }

        updateGroupVisibility(artistLabel, artistTagsContainer)
        updateGroupVisibility(copyrightLabel, copyrightTagsContainer)
        updateGroupVisibility(characterLabel, characterTagsContainer)
        updateGroupVisibility(generalLabel, generalTagsContainer)
        updateDividers()
    }

    private fun updateDividers() {
        val groups = listOf(
            artistTagsContainer to dividerArtist,
            copyrightTagsContainer to dividerCopyright,
            characterTagsContainer to dividerCharacter,
            generalTagsContainer to null
        )

        for (i in groups.indices) {
            val (group, divider) = groups[i]
            if (divider == null) continue

            val currentVisible = group.isVisible
            val hasVisibleBelow = groups.drop(i + 1).any { it.first.isVisible }
            divider.visibility = if (currentVisible && hasVisibleBelow) View.VISIBLE else View.GONE
        }
    }

    private fun updateGroupVisibility(label: TextView, group: ChipGroup) {
        val visible = group.isNotEmpty()
        label.visibility = if (visible) View.VISIBLE else View.GONE
        group.visibility = if (visible) View.VISIBLE else View.GONE
    }

    override fun onStop() {
        super.onStop()
        TagTypeCache.flush(this)
    }

    private fun copyToClipboard(label: String, text: String, toastText: String) {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, toastText, Toast.LENGTH_SHORT).show()
    }
}
