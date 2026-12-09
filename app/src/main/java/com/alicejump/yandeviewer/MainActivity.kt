package com.alicejump.yandeviewer

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.EditText
import android.widget.Filter
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.widget.Toolbar
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import androidx.paging.ExperimentalPagingApi
import androidx.paging.PagingData
import androidx.paging.filter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.alicejump.yandeviewer.adapter.PostAdapter
import com.alicejump.yandeviewer.data.BlacklistManager
import com.alicejump.yandeviewer.data.BrowsingHistoryManager
import com.alicejump.yandeviewer.data.DetailPostCache
import com.alicejump.yandeviewer.data.FavoritesManager
import com.alicejump.yandeviewer.model.Post
import com.alicejump.yandeviewer.network.GitHubApiClient
import com.alicejump.yandeviewer.network.GitHubRelease
import com.alicejump.yandeviewer.network.NetworkClient
import com.alicejump.yandeviewer.network.NetworkSettings
import com.alicejump.yandeviewer.network.NetworkSettingsManager
import com.alicejump.yandeviewer.network.ProxyMode
import com.alicejump.yandeviewer.network.TrafficChannel
import com.alicejump.yandeviewer.sync.ArtistSyncer
import com.alicejump.yandeviewer.tool.downloadImage
import com.alicejump.yandeviewer.utils.VersionUtils
import com.alicejump.yandeviewer.utils.getArtistDisplayName
import com.alicejump.yandeviewer.viewmodel.ArtistCache
import com.alicejump.yandeviewer.viewmodel.PostViewModel
import com.alicejump.yandeviewer.viewmodel.TagTypeCache
import com.alicejump.yandeviewer.viewmodel.UpdateCheckState
import com.alicejump.yandeviewer.viewmodel.UpdateViewModel
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.navigation.NavigationView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalPagingApi::class)
class MainActivity : AppCompatActivity(), NavigationView.OnNavigationItemSelectedListener {
    private lateinit var tagChipGroup: ChipGroup
    private lateinit var drawerLayout: DrawerLayout
    private val selectedTags = linkedSetOf<String>()

    private val postViewModel by viewModels<PostViewModel>()
    private val updateViewModel by viewModels<UpdateViewModel>()
    private lateinit var postAdapter: PostAdapter

    private lateinit var recyclerView: RecyclerView
    private lateinit var searchBox: AutoCompleteTextView

    private lateinit var ratingSCheckbox: MaterialButton
    private lateinit var ratingQCheckbox: MaterialButton
    private lateinit var ratingECheckbox: MaterialButton

    private lateinit var swipeRefreshLayout: SwipeRefreshLayout
    private lateinit var fabScrollToTop: FloatingActionButton
    private lateinit var fabRefresh: FloatingActionButton

    private lateinit var tagCompletionAdapter: ArrayAdapter<String>
    @Volatile
    private var allAvailableTags: List<String> = emptyList()
    private var completionJob: Job? = null
    private var downloadId: Long = 0

    private var lastClickTime: Long = 0

    enum class FeedMode {
        NORMAL,
        FAVORITES,
        HISTORY
    }

    private var currentMode = FeedMode.NORMAL

    private fun currentModeTitle(): String = when (currentMode) {
        FeedMode.NORMAL -> getString(R.string.app_name)
        FeedMode.FAVORITES -> getString(R.string.my_favorites)
        FeedMode.HISTORY -> getString(R.string.history)
    }

    private fun selectedRatingCodes(): Set<String> {
        val codes = linkedSetOf<String>()
        if (ratingSCheckbox.isChecked) codes += "s"
        if (ratingQCheckbox.isChecked) codes += "q"
        if (ratingECheckbox.isChecked) codes += "e"
        return codes
    }

    private fun buildServerQueryTags(): String {
        val queryTags = mutableListOf<String>()
        queryTags += selectedTags
        val ratings = selectedRatingCodes()
        when (ratings.size) {
            1 -> queryTags += "rating:${ratings.first()}"
            2 -> {
                val excluded = (setOf("s", "q", "e") - ratings).first()
                queryTags += "-rating:$excluded"
            }
            // 0 or 3 ratings selected -> all ratings allowed
        }
        return queryTags.joinToString(" ")
    }

    private fun loadFeed() {
        val checkedRatings = selectedRatingCodes()
        val activeBlacklist = BlacklistManager.getAll()

        when (currentMode) {
            FeedMode.NORMAL -> {
                if (!postAdapter.isSelectionActive()) {
                    supportActionBar?.title = getString(R.string.app_name)
                }
                val serverQuery = buildServerQueryTags()
                if (!postViewModel.search(serverQuery)) {
                    postAdapter.refresh()
                }
            }

            FeedMode.FAVORITES -> {
                if (!postAdapter.isSelectionActive()) {
                    supportActionBar?.title = getString(R.string.my_favorites)
                }
                lifecycleScope.launch {
                    val all = FavoritesManager.getAll(this@MainActivity)
                    val filtered = filterLocalPosts(all, selectedTags, checkedRatings, activeBlacklist)
                    postAdapter.submitData(lifecycle, PagingData.from(filtered))
                }
            }

            FeedMode.HISTORY -> {
                if (!postAdapter.isSelectionActive()) {
                    supportActionBar?.title = getString(R.string.history)
                }
                lifecycleScope.launch {
                    val all = BrowsingHistoryManager.getAll(this@MainActivity)
                    val filtered = filterLocalPosts(all, selectedTags, checkedRatings, activeBlacklist)
                    postAdapter.submitData(lifecycle, PagingData.from(filtered))
                }
            }
        }
    }

    private fun switchMode(mode: FeedMode) {
        currentMode = mode
        postViewModel.enableSearch(mode == FeedMode.NORMAL)

        swipeRefreshLayout.isRefreshing = false
        swipeRefreshLayout.isEnabled = mode == FeedMode.NORMAL

        if (mode == FeedMode.NORMAL) {
            fabRefresh.show()
        } else {
            fabRefresh.hide()
        }

        loadFeed()
    }

    private val onDownloadComplete: BroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
            if (id == downloadId) {
                val downloadManager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
                val uri = downloadManager.getUriForDownloadedFile(id)
                installApk(uri)
            }
        }
    }

    private val detailActivityLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                val position = result.data?.getIntExtra("position", -1)
                if (position != -1 && position != null) {
                    recyclerView.scrollToPosition(position)
                }
            }
        }

    companion object {
        const val NEW_SEARCH_TAG = "NEW_SEARCH_TAG"
        const val EXTRA_RATING_S = "extra_rating_s"
        const val EXTRA_RATING_Q = "extra_rating_Q"
        const val EXTRA_RATING_E = "extra_rating_e"
        private const val COMPLETION_LIMIT = 40
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NetworkSettingsManager.initialize(this)
        BlacklistManager.initialize(this)
        setContentView(R.layout.activity_main)

        val toolbar: Toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)

        drawerLayout = findViewById(R.id.drawer_layout)
        val navView: NavigationView = findViewById(R.id.nav_view)

        val toggle = ActionBarDrawerToggle(
            this, drawerLayout, toolbar, R.string.navigation_drawer_open, R.string.navigation_drawer_close
        )
        drawerLayout.addDrawerListener(toggle)
        toggle.syncState()

        navView.setNavigationItemSelectedListener(this)

        ContextCompat.registerReceiver(
            this,
            onDownloadComplete,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        setupViews()
        restoreCheckboxStates()
        setupRecyclerView()
        setupSearch()
        setupBackPressedHandler()

        // Ensure initial query reflects restored rating buttons if handleIntent did not already search
        if (intent?.getStringExtra(NEW_SEARCH_TAG) == null) {
            postViewModel.search(buildServerQueryTags())
        }

        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                ArtistCache.initialize(this@MainActivity)
            }
            ArtistSyncer.launchSync(this@MainActivity)
            TagTypeCache.tagTypes.collectLatest { tagMap ->
                val merged = withContext(Dispatchers.Default) {
                    val set = LinkedHashSet<String>(tagMap.size + 16384)
                    set.addAll(tagMap.keys)
                    set.addAll(ArtistCache.getAllArtistNames())
                    set.toList()
                }
                allAvailableTags = merged
            }
        }

        observeViewModels()

        lifecycleScope.launch {
            postAdapter.loadStateFlow.collect { loadState ->
                swipeRefreshLayout.isRefreshing =
                    currentMode == FeedMode.NORMAL &&
                        loadState.refresh is androidx.paging.LoadState.Loading
            }
        }

        updateViewModel.checkForUpdate(this, "AliceJump", "YandeReViewer")
    }

    override fun onDestroy() {
        completionJob?.cancel()
        super.onDestroy()
        runCatching { unregisterReceiver(onDownloadComplete) }
    }

    private fun setupViews() {
        recyclerView = findViewById(R.id.recyclerView)
        searchBox = findViewById(R.id.searchBox)
        ratingSCheckbox = findViewById(R.id.rating_s_checkbox)
        ratingQCheckbox = findViewById(R.id.rating_q_checkbox)
        ratingECheckbox = findViewById(R.id.rating_e_checkbox)
        swipeRefreshLayout = findViewById(R.id.swipeRefreshLayout)
        tagChipGroup = findViewById(R.id.tagChipGroup)
        fabScrollToTop = findViewById(R.id.fab_scroll_to_top)
        fabRefresh = findViewById(R.id.fab_refresh)

        swipeRefreshLayout.setOnRefreshListener {
            loadFeed()
        }

        fabRefresh.setOnClickListener {
            loadFeed()
        }

        fabScrollToTop.setOnClickListener {
            recyclerView.smoothScrollToPosition(0)
        }

        val ratingListener = {
            performSearch()
        }

        ratingSCheckbox.setOnClickListener { ratingListener() }
        ratingQCheckbox.setOnClickListener { ratingListener() }
        ratingECheckbox.setOnClickListener { ratingListener() }
    }

    private fun restoreCheckboxStates() {
        val prefs = getSharedPreferences("rating_state", MODE_PRIVATE)
        ratingSCheckbox.isChecked = prefs.getBoolean(EXTRA_RATING_S, false)
        ratingQCheckbox.isChecked = prefs.getBoolean(EXTRA_RATING_Q, false)
        ratingECheckbox.isChecked = prefs.getBoolean(EXTRA_RATING_E, false)
    }

    private fun createPassthroughCompletionAdapter(): ArrayAdapter<String> {
        val backing = mutableListOf<String>()
        return object : ArrayAdapter<String>(this, android.R.layout.simple_dropdown_item_1line, backing) {
            private val passthroughFilter = object : Filter() {
                override fun performFiltering(constraint: CharSequence?): FilterResults {
                    return FilterResults().apply {
                        values = backing.toList()
                        count = backing.size
                    }
                }

                override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
                    notifyDataSetChanged()
                }
            }

            override fun getFilter(): Filter = passthroughFilter
        }
    }

    private fun setupSearch() {
        tagCompletionAdapter = createPassthroughCompletionAdapter()
        searchBox.setAdapter(tagCompletionAdapter)
        searchBox.threshold = 1

        searchBox.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                event?.keyCode == KeyEvent.KEYCODE_ENTER
            ) {
                val text = searchBox.text.toString().trim()
                if (text.isNotEmpty()) {
                    text.split(Regex("\\s+")).filter { it.isNotBlank() }.forEach { addTag(it) }
                    searchBox.setText("")
                }
                performSearch()
                true
            } else {
                false
            }
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val raw = s?.toString().orEmpty()
                val token = raw.substringAfterLast(' ').trim()
                completionJob?.cancel()
                if (token.isEmpty()) {
                    tagCompletionAdapter.clear()
                    tagCompletionAdapter.notifyDataSetChanged()
                    return
                }
                completionJob = lifecycleScope.launch {
                    delay(120)
                    val snapshot = allAvailableTags
                    val matches = withContext(Dispatchers.Default) {
                        val needle = token.lowercase()
                        val prefixMatches = ArrayList<String>(COMPLETION_LIMIT)
                        val containsMatches = ArrayList<String>(COMPLETION_LIMIT)
                        for (candidate in snapshot) {
                            val lower = candidate.lowercase()
                            if (lower.startsWith(needle)) {
                                prefixMatches.add(candidate)
                                if (prefixMatches.size >= COMPLETION_LIMIT) break
                            } else if (containsMatches.size < COMPLETION_LIMIT && lower.contains(needle)) {
                                containsMatches.add(candidate)
                            }
                        }
                        if (prefixMatches.size >= COMPLETION_LIMIT) {
                            prefixMatches
                        } else {
                            (prefixMatches + containsMatches).take(COMPLETION_LIMIT)
                        }
                    }
                    tagCompletionAdapter.clear()
                    tagCompletionAdapter.addAll(matches)
                    tagCompletionAdapter.notifyDataSetChanged()
                    if (matches.isNotEmpty() && searchBox.hasFocus()) {
                        searchBox.showDropDown()
                    }
                }
            }
        })

        searchBox.setOnItemClickListener { parent, _, position, _ ->
            val tag = parent.getItemAtPosition(position) as? String ?: return@setOnItemClickListener
            val currentText = searchBox.text?.toString().orEmpty()
            val prefixTokens = currentText.substringBeforeLast(' ', missingDelimiterValue = "")
                .trim()
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
            prefixTokens.forEach { addTag(it) }
            addTag(tag)
            searchBox.setText("")
            performSearch()
        }

        handleIntent(intent)
    }

    private fun setupRecyclerView() {
        postAdapter = PostAdapter(
            onPostClick = { post, position, imageView ->
                val currentTime = System.currentTimeMillis()
                if (currentTime - lastClickTime < 500) return@PostAdapter
                lastClickTime = currentTime

                val layoutManager = recyclerView.layoutManager as StaggeredGridLayoutManager
                val firstVisiblePositions = IntArray(layoutManager.spanCount)
                layoutManager.findFirstVisibleItemPositions(firstVisiblePositions)
                val firstVisible = firstVisiblePositions.minOrNull() ?: 0

                val lastVisiblePositions = IntArray(layoutManager.spanCount)
                layoutManager.findLastVisibleItemPositions(lastVisiblePositions)
                val lastVisible = lastVisiblePositions.maxOrNull() ?: 0

                val intent = Intent(this, DetailActivity::class.java).apply {
                    val posts = postAdapter.snapshot().items
                    putExtra(DetailActivity.EXTRA_POSTS_CACHE_KEY, DetailPostCache.put(posts))
                    putExtra(DetailActivity.EXTRA_POST_ID, post.id)
                    putExtra("position", position)
                    putExtra("first_visible_position", firstVisible)
                    putExtra("last_visible_position", lastVisible)
                    putExtra("grid_span_count", getPostGridSpanCount())
                    putExtra(EXTRA_RATING_S, ratingSCheckbox.isChecked)
                    putExtra(EXTRA_RATING_Q, ratingQCheckbox.isChecked)
                    putExtra(EXTRA_RATING_E, ratingECheckbox.isChecked)
                }

                val transitionName = "image_transition_${post.id}"
                imageView.transitionName = transitionName
                intent.putExtra("transition_name", transitionName)

                val options = ActivityOptionsCompat.makeSceneTransitionAnimation(
                    this, imageView, transitionName
                )
                detailActivityLauncher.launch(intent, options)
            },
            onSelectionChange = { count ->
                if (count > 0) showSelectionMenu(count) else hideSelectionMenu()
            }
        )

        recyclerView.layoutManager =
            StaggeredGridLayoutManager(getPostGridSpanCount(), StaggeredGridLayoutManager.VERTICAL)
        recyclerView.adapter = postAdapter

        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                val layoutManager = recyclerView.layoutManager as StaggeredGridLayoutManager
                val firstVisiblePositions = IntArray(layoutManager.spanCount)
                layoutManager.findFirstVisibleItemPositions(firstVisiblePositions)
                val firstVisible = firstVisiblePositions.minOrNull() ?: 0
                if (firstVisible > 0) {
                    fabScrollToTop.show()
                    if (currentMode == FeedMode.NORMAL) {
                        fabRefresh.show()
                    } else {
                        fabRefresh.hide()
                    }
                } else {
                    fabScrollToTop.hide()
                    fabRefresh.hide()
                }
            }
        })
    }

    private fun getPostGridSpanCount(): Int {
        return if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 3 else 2
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        menu.findItem(R.id.action_download)?.isVisible = false
        menu.findItem(R.id.action_copy_links)?.isVisible = false
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val selectedPosts = postAdapter.getSelectedItems()
        return when (item.itemId) {
            R.id.action_download -> {
                if (selectedPosts.isEmpty()) {
                    Toast.makeText(this, R.string.no_items_selected, Toast.LENGTH_SHORT).show()
                    return true
                }
                selectedPosts.forEach { post ->
                    downloadImage(this, post, false)
                }
                Toast.makeText(
                    this,
                    getString(R.string.started_downloading_multiple_items, selectedPosts.size),
                    Toast.LENGTH_SHORT
                ).show()
                postAdapter.clearSelection()
                hideSelectionMenu()
                true
            }
            R.id.action_copy_links -> {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                val links = selectedPosts.joinToString("\n\n") { it.file_url }
                val clip = ClipData.newPlainText("Yande.re Links", links)
                clipboard.setPrimaryClip(clip)
                Toast.makeText(this, R.string.links_copied_to_clipboard, Toast.LENGTH_SHORT).show()
                postAdapter.clearSelection()
                hideSelectionMenu()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun showSelectionMenu(count: Int) {
        supportActionBar?.title = getString(R.string.items_selected, count)
        val menu = findViewById<Toolbar>(R.id.toolbar).menu
        menu.findItem(R.id.action_download)?.isVisible = true
        menu.findItem(R.id.action_copy_links)?.isVisible = true
    }

    private fun hideSelectionMenu() {
        supportActionBar?.title = currentModeTitle()
        val menu = findViewById<Toolbar>(R.id.toolbar).menu
        menu.findItem(R.id.action_download)?.isVisible = false
        menu.findItem(R.id.action_copy_links)?.isVisible = false
    }

    private fun addTag(tag: String) {
        val cleanTag = tag.trim()
        if (cleanTag.isEmpty()) return
        val artistId = ArtistCache.getArtistId(cleanTag)
        val artist = artistId?.let { ArtistCache.getArtist(it) }

        val originalName: String
        val displayName: String

        if (artist != null) {
            originalName = artist.name
            displayName = getArtistDisplayName(artist)
        } else {
            originalName = cleanTag
            displayName = cleanTag
        }

        if (selectedTags.contains(originalName)) return
        selectedTags.add(originalName)

        val chip = Chip(this).apply {
            text = displayName
            isCloseIconVisible = true

            val typeNum = if (artist != null) 1 else TagTypeCache.tagTypes.value[cleanTag]
            val color = when {
                cleanTag.startsWith("rating:s") -> "#4CAF50".toColorInt()
                cleanTag.startsWith("rating:q") -> "#FFC107".toColorInt()
                cleanTag.startsWith("rating:e") -> "#F44336".toColorInt()
                typeNum == 1 -> "#F06292".toColorInt()
                typeNum == 3 -> "#BA68C8".toColorInt()
                typeNum == 4 -> "#7986CB".toColorInt()
                typeNum == 5 -> "#4DB6AC".toColorInt()
                typeNum == 0 -> "#90A4AE".toColorInt()
                else -> "#BDBDBD".toColorInt()
            }

            chipBackgroundColor = ColorStateList.valueOf(color)
            setTextColor(Color.WHITE)

            setOnCloseIconClickListener {
                selectedTags.remove(originalName)
                tagChipGroup.removeView(this)
                performSearch()
            }

            setOnLongClickListener {
                val clipboard = context.getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Tag", originalName))
                Toast.makeText(context, getString(R.string.tag_copied_to_clipboard), Toast.LENGTH_SHORT).show()
                true
            }
        }
        tagChipGroup.addView(chip)
    }

    private fun observeViewModels() {
        lifecycleScope.launch {
            combine(postViewModel.posts, BlacklistManager.blacklistFlow) { pagingData, blacklist ->
                pagingData.filter { post ->
                    !BlacklistManager.isPostBlacklisted(post.tags, blacklist)
                }
            }.collectLatest { filteredPagingData ->
                if (currentMode == FeedMode.NORMAL) {
                    postAdapter.submitData(filteredPagingData)
                }
            }
        }

        lifecycleScope.launch {
            BlacklistManager.blacklistFlow.collectLatest {
                if (currentMode == FeedMode.FAVORITES || currentMode == FeedMode.HISTORY) {
                    loadFeed()
                }
            }
        }

        lifecycleScope.launch {
            updateViewModel.updateState.collect { state ->
                when (state) {
                    is UpdateCheckState.UpdateAvailable -> showUpdateDialog(state.release)
                    is UpdateCheckState.Error -> {
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.update_check_failed, state.message),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun filterLocalPosts(
        source: List<Post>,
        tags: Set<String>,
        ratings: Set<String>,
        blacklist: Set<String>
    ): List<Post> {
        return source.filter { post ->
            if (BlacklistManager.isPostBlacklisted(post.tags, blacklist)) return@filter false
            if (ratings.isNotEmpty() && ratings.size < 3 && post.rating.lowercase() !in ratings) {
                return@filter false
            }
            if (tags.isEmpty()) return@filter true
            val postTokens = post.tags.trim().split(Regex("\\s+")).toSet()
            tags.all { tag ->
                when {
                    tag.startsWith("rating:") -> post.rating.equals(tag.removePrefix("rating:"), ignoreCase = true)
                    tag.startsWith("-rating:") -> !post.rating.equals(tag.removePrefix("-rating:"), ignoreCase = true)
                    else -> tag in postTokens
                }
            }
        }
    }

    private fun performSearch() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(searchBox.windowToken, 0)
        saveCheckboxStates()
        loadFeed()
    }

    private fun showUpdateDialog(latestRelease: GitHubRelease) {
        lifecycleScope.launch {
            val currentVersion = try {
                packageManager.getPackageInfo(packageName, 0).versionName ?: "0.0.0"
            } catch (_: Exception) {
                "0.0.0"
            }
            val changelog = withContext(Dispatchers.IO) {
                try {
                    val allReleases = GitHubApiClient.api.getAllReleases("AliceJump", "YandeReViewer")
                    val newerReleases = allReleases
                        .filter { VersionUtils.isNewerVersion(it.tagName, currentVersion) }
                        .sortedWith { a, b ->
                            when {
                                VersionUtils.isNewerVersion(b.tagName, a.tagName) -> -1
                                VersionUtils.isNewerVersion(a.tagName, b.tagName) -> 1
                                else -> 0
                            }
                        }
                    newerReleases.joinToString("\n\n") {
                        getString(R.string.version_text, it.tagName, it.body)
                    }
                } catch (_: Exception) {
                    getString(R.string.version_text, latestRelease.tagName, latestRelease.body)
                }
            }

            if (isFinishing || isDestroyed) return@launch

            AlertDialog.Builder(this@MainActivity)
                .setTitle(getString(R.string.new_version_available, latestRelease.name.ifBlank { latestRelease.tagName }))
                .setMessage(changelog.ifBlank { getString(R.string.no_changelog_available) })
                .setPositiveButton(R.string.update_now) { dialog, _ ->
                    val apkAsset = latestRelease.assets.firstOrNull { it.downloadUrl.endsWith(".apk", ignoreCase = true) }
                    if (apkAsset != null) {
                        startDownload(apkAsset.downloadUrl, latestRelease.tagName)
                    } else {
                        Toast.makeText(this@MainActivity, R.string.no_apk_found, Toast.LENGTH_SHORT).show()
                    }
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.ignore_this_version) { dialog, _ ->
                    updateViewModel.ignoreThisVersion(this@MainActivity, latestRelease.tagName)
                    dialog.dismiss()
                }
                .setNeutralButton(R.string.remind_me_in_7_days) { dialog, _ ->
                    updateViewModel.snoozeUpdate(this@MainActivity, 7)
                    dialog.dismiss()
                }
                .setCancelable(false)
                .show()
        }
    }

    private fun startDownload(url: String, version: String) {
        val downloadManager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
        val request = DownloadManager.Request(url.toUri())
            .setTitle(getString(R.string.yandereviewer_update))
            .setDescription(getString(R.string.downloading_version, version))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(
                this, Environment.DIRECTORY_DOWNLOADS, "YandeReViewer-$version.apk"
            )
        downloadId = downloadManager.enqueue(request)
        Toast.makeText(this, R.string.download_started, Toast.LENGTH_SHORT).show()
    }

    private fun installApk(uri: Uri?) {
        if (uri == null) {
            Toast.makeText(this, R.string.install_update_failed, Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        }.onFailure {
            Toast.makeText(this, R.string.install_update_failed, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.hasExtra(EXTRA_RATING_S) == true) {
            ratingSCheckbox.isChecked = intent.getBooleanExtra(EXTRA_RATING_S, false)
            ratingQCheckbox.isChecked = intent.getBooleanExtra(EXTRA_RATING_Q, false)
            ratingECheckbox.isChecked = intent.getBooleanExtra(EXTRA_RATING_E, false)
            saveCheckboxStates()
        }
        intent?.getStringExtra(NEW_SEARCH_TAG)?.let { tag ->
            selectedTags.clear()
            tagChipGroup.removeAllViews()
            addTag(tag)
            if (currentMode != FeedMode.NORMAL) {
                switchMode(FeedMode.NORMAL)
            } else {
                performSearch()
            }
        }
    }

    private fun saveCheckboxStates() {
        val prefs = getSharedPreferences("rating_state", MODE_PRIVATE)
        prefs.edit().apply {
            putBoolean(EXTRA_RATING_S, ratingSCheckbox.isChecked)
            putBoolean(EXTRA_RATING_Q, ratingQCheckbox.isChecked)
            putBoolean(EXTRA_RATING_E, ratingECheckbox.isChecked)
            apply()
        }
    }

    override fun onStop() {
        super.onStop()
        saveCheckboxStates()
        TagTypeCache.flush(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        TagTypeCache.flush(this)
    }

    override fun onNavigationItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.nav_favorite_tags -> startActivity(Intent(this, FavoriteTagsActivity::class.java))
            R.id.nav_blacklist_tags -> startActivity(Intent(this, BlacklistActivity::class.java))
            R.id.nav_favorite_images -> switchMode(FeedMode.FAVORITES)
            R.id.nav_history -> switchMode(FeedMode.HISTORY)
            R.id.nav_network_settings -> showNetworkSettingsDialog()
        }
        drawerLayout.closeDrawer(GravityCompat.START)
        return true
    }

    private fun showNetworkSettingsDialog() {
        val current = NetworkSettingsManager.settings.value
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }

        val modeTitle = TextView(this).apply {
            text = getString(R.string.proxy_mode_label)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(6))
        }
        root.addView(modeTitle)

        val radioGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
        }
        val rbSystem = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.proxy_mode_system)
        }
        val rbDirect = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.proxy_mode_direct)
        }
        val rbHttp = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.proxy_mode_http)
        }
        val rbSocks5 = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.proxy_mode_socks5)
        }
        radioGroup.addView(rbSystem)
        radioGroup.addView(rbDirect)
        radioGroup.addView(rbHttp)
        radioGroup.addView(rbSocks5)
        root.addView(radioGroup)

        when (current.mode) {
            ProxyMode.SYSTEM -> radioGroup.check(rbSystem.id)
            ProxyMode.DIRECT -> radioGroup.check(rbDirect.id)
            ProxyMode.HTTP -> radioGroup.check(rbHttp.id)
            ProxyMode.SOCKS5 -> radioGroup.check(rbSocks5.id)
        }

        val hostInput = EditText(this).apply {
            hint = getString(R.string.proxy_host_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            setText(current.host.ifBlank { "127.0.0.1" })
        }
        val portInput = EditText(this).apply {
            hint = getString(R.string.proxy_port_hint)
            inputType = InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
            setText(current.port?.toString() ?: "10809")
        }
        val customFieldsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(8))
            addView(hostInput)
            addView(portInput)
        }
        root.addView(customFieldsContainer)

        fun selectedMode(): ProxyMode = when (radioGroup.checkedRadioButtonId) {
            rbDirect.id -> ProxyMode.DIRECT
            rbHttp.id -> ProxyMode.HTTP
            rbSocks5.id -> ProxyMode.SOCKS5
            else -> ProxyMode.SYSTEM
        }

        fun syncCustomFieldsVisibility() {
            val custom = selectedMode() == ProxyMode.HTTP || selectedMode() == ProxyMode.SOCKS5
            customFieldsContainer.visibility = if (custom) View.VISIBLE else View.GONE
        }
        syncCustomFieldsVisibility()
        radioGroup.setOnCheckedChangeListener { _, _ -> syncCustomFieldsVisibility() }

        val directMediaSwitch = SwitchCompat(this).apply {
            text = getString(R.string.direct_media_title)
            isChecked = current.directMedia
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(10), 0, dp(4))
        }
        val directMediaSummary = TextView(this).apply {
            text = getString(R.string.direct_media_summary)
            textSize = 12.5f
            alpha = 0.8f
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(directMediaSwitch)
        root.addView(directMediaSummary)

        val probeStatusText = TextView(this).apply {
            textSize = 12.5f
            visibility = View.GONE
            setPadding(0, dp(4), 0, dp(8))
        }

        fun buildDraftSettings(): NetworkSettings {
            val mode = selectedMode()
            val custom = mode == ProxyMode.HTTP || mode == ProxyMode.SOCKS5
            val host = if (custom) hostInput.text?.toString().orEmpty().trim() else ""
            val port = if (custom) portInput.text?.toString().orEmpty().trim().toIntOrNull() else null
            return NetworkSettings(
                mode = mode,
                host = host,
                port = port,
                directMedia = directMediaSwitch.isChecked
            ).validate()
        }

        fun routeDescription(settings: NetworkSettings, channel: TrafficChannel): String {
            return when (val effective = settings.effectiveMode(channel)) {
                ProxyMode.DIRECT -> "DIRECT"
                ProxyMode.SYSTEM -> "SYSTEM"
                ProxyMode.HTTP, ProxyMode.SOCKS5 -> "${effective.name} ${settings.host}:${settings.port}"
            }
        }

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
        }
        val btnTestApi = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.test_api_connection)
        }
        val btnTestCdn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.test_cdn_connection)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8)
            }
        }
        buttonRow.addView(btnTestApi)
        buttonRow.addView(btnTestCdn)
        root.addView(buttonRow)
        root.addView(probeStatusText)

        var probeJob: Job? = null

        btnTestApi.setOnClickListener {
            val draft = try {
                buildDraftSettings()
            } catch (e: IllegalArgumentException) {
                probeStatusText.visibility = View.VISIBLE
                probeStatusText.text = e.message
                return@setOnClickListener
            }
            probeJob?.cancel()
            probeStatusText.visibility = View.VISIBLE
            probeStatusText.text = getString(R.string.network_probe_testing)
            probeJob = lifecycleScope.launch {
                val res = NetworkClient.probeApi(draft)
                val route = routeDescription(draft, TrafficChannel.API)
                probeStatusText.text = if (res.success) {
                    getString(R.string.network_probe_api_ok, route, res.detail)
                } else {
                    getString(R.string.network_probe_api_fail, route, res.detail)
                }
            }
        }

        btnTestCdn.setOnClickListener {
            val draft = try {
                buildDraftSettings()
            } catch (e: IllegalArgumentException) {
                probeStatusText.visibility = View.VISIBLE
                probeStatusText.text = e.message
                return@setOnClickListener
            }
            probeJob?.cancel()
            probeStatusText.visibility = View.VISIBLE
            probeStatusText.text = getString(R.string.network_probe_testing)
            probeJob = lifecycleScope.launch {
                val res = NetworkClient.probeMediaCdn(draft)
                val route = routeDescription(draft, TrafficChannel.MEDIA)
                probeStatusText.text = if (res.success) {
                    getString(R.string.network_probe_cdn_ok, route, res.detail)
                } else {
                    getString(R.string.network_probe_cdn_fail, route, res.detail)
                }
            }
        }

        val scrollView = ScrollView(this).apply {
            addView(root)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.network_settings)
            .setView(scrollView)
            .setPositiveButton(R.string.save_settings, null)
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                probeJob?.cancel()
            }
            .setOnDismissListener {
                probeJob?.cancel()
            }
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val saved = NetworkSettingsManager.update(this, buildDraftSettings())
                    Toast.makeText(this, R.string.network_settings_saved, Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                    if (currentMode == FeedMode.NORMAL && saved != current) {
                        postAdapter.refresh()
                    }
                } catch (e: IllegalArgumentException) {
                    probeStatusText.visibility = View.VISIBLE
                    probeStatusText.text = e.message
                }
            }
        }
        dialog.show()
    }

    private fun setupBackPressedHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    drawerLayout.closeDrawer(GravityCompat.START)
                    return
                }
                if (postAdapter.isSelectionActive()) {
                    postAdapter.clearSelection()
                    hideSelectionMenu()
                    return
                }
                if (currentMode != FeedMode.NORMAL) {
                    switchMode(FeedMode.NORMAL)
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })
    }
}
