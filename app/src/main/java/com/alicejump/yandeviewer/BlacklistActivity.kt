package com.alicejump.yandeviewer

import android.os.Bundle
import android.text.InputType
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import com.alicejump.yandeviewer.data.BlacklistManager
import com.alicejump.yandeviewer.utils.getArtistDisplayName
import com.alicejump.yandeviewer.viewmodel.ArtistCache
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup

class BlacklistActivity : AppCompatActivity() {

    private lateinit var chipGroup: ChipGroup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BlacklistManager.initialize(this)
        setContentView(R.layout.activity_blacklist)

        val headerView = findViewById<com.google.android.material.appbar.AppBarLayout>(R.id.appBarLayout)
        val toolbar: Toolbar? = headerView?.findViewById(R.id.toolbar)
        toolbar?.let {
            setSupportActionBar(it)
            supportActionBar?.title = getString(R.string.blacklist_tags)
            supportActionBar?.setDisplayHomeAsUpEnabled(true)
        }

        chipGroup = findViewById(R.id.blacklist_chip_group)
        loadBlacklistTags()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                finish()
            }
        })
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(Menu.NONE, MENU_ADD_TAG, Menu.NONE, R.string.add_to_blacklist)
            .setIcon(android.R.drawable.ic_input_add)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                onBackPressedDispatcher.onBackPressed()
                true
            }
            MENU_ADD_TAG -> {
                showAddBlacklistTagDialog()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun showAddBlacklistTagDialog() {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val input = EditText(this).apply {
            hint = getString(R.string.search_hint)
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
        }
        val container = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.add_to_blacklist)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.isNotEmpty()) {
                    raw.split(Regex("\\s+")).filter { it.isNotBlank() }.forEach { token ->
                        BlacklistManager.add(token, this)
                    }
                    loadBlacklistTags()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun loadBlacklistTags() {
        chipGroup.removeAllViews()

        val blacklistTags = BlacklistManager.getAll().sorted()
        if (blacklistTags.isEmpty()) {
            Toast.makeText(this, R.string.blacklist_is_empty, Toast.LENGTH_SHORT).show()
            return
        }

        blacklistTags.forEach { tag ->
            chipGroup.addView(createTagChip(tag))
        }
    }

    private fun createTagChip(tagName: String): Chip {
        val displayName = ArtistCache.getArtistId(tagName)?.let { artistId ->
            ArtistCache.getArtist(artistId)?.let { getArtistDisplayName(it) }
        } ?: tagName

        return Chip(this).apply {
            text = displayName
            isClickable = true
            isLongClickable = true
            isCloseIconVisible = true

            setOnCloseIconClickListener {
                removeTag(this, tagName)
            }

            setOnLongClickListener {
                showTagContextMenu(this, tagName)
                true
            }
        }
    }

    private fun removeTag(chip: Chip, tagName: String) {
        BlacklistManager.remove(tagName, this)
        chipGroup.removeView(chip)
        Toast.makeText(
            this,
            getString(R.string.removed_from_blacklist, tagName),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun showTagContextMenu(chip: Chip, tagName: String) {
        PopupMenu(this, chip).apply {
            menu.add(R.string.delete)
            setOnMenuItemClickListener { item ->
                when (item.title) {
                    getString(R.string.delete) -> {
                        removeTag(chip, tagName)
                        true
                    }
                    else -> false
                }
            }
            show()
        }
    }

    companion object {
        private const val MENU_ADD_TAG = 1001
    }
}
