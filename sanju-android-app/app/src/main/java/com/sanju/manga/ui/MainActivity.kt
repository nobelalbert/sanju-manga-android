package com.sanju.manga.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.sanju.manga.R
import com.sanju.manga.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var activeTabTag: String = TAG_EXPLORE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        EdgeToEdgeHelper.applyTopSystemBarInset(binding.fragmentContainer)
        EdgeToEdgeHelper.applyBottomSystemBarInset(binding.bottomNav)

        if (savedInstanceState != null) {
            activeTabTag = savedInstanceState.getString(STATE_ACTIVE_TAB, TAG_EXPLORE)
        }

        setupBottomNav()

        if (savedInstanceState == null) {
            showTab(TAG_EXPLORE)
            binding.bottomNav.selectedItemId = R.id.nav_explore
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ACTIVE_TAB, activeTabTag)
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            val tag = when (item.itemId) {
                R.id.nav_explore -> TAG_EXPLORE
                R.id.nav_library -> TAG_LIBRARY
                R.id.nav_history -> TAG_HISTORY
                R.id.nav_sources -> TAG_SOURCES
                else -> return@setOnItemSelectedListener false
            }
            showTab(tag)
            true
        }
    }

    private fun showTab(tag: String) {
        val fm = supportFragmentManager
        val transaction = fm.beginTransaction()

        val allTags = listOf(TAG_EXPLORE, TAG_LIBRARY, TAG_HISTORY, TAG_SOURCES)
        for (existingTag in allTags) {
            val frag = fm.findFragmentByTag(existingTag)
            if (frag != null && existingTag != tag) {
                transaction.hide(frag)
            }
        }

        var target = fm.findFragmentByTag(tag)
        if (target == null) {
            target = createFragmentForTag(tag)
            transaction.add(R.id.fragmentContainer, target, tag)
        } else {
            transaction.show(target)
        }

        transaction.commit()
        activeTabTag = tag

        // Refresh stateful tabs when switching back to them
        when (target) {
            is LibraryFragment -> target.refreshLibrary()
            is HistoryFragment -> target.refreshHistory()
        }
    }

    private fun createFragmentForTag(tag: String): Fragment = when (tag) {
        TAG_EXPLORE -> ExploreFragment()
        TAG_LIBRARY -> LibraryFragment()
        TAG_HISTORY -> HistoryFragment()
        TAG_SOURCES -> SourcesFragment()
        else -> ExploreFragment()
    }

    fun switchToExplore(query: String? = null) {
        binding.bottomNav.selectedItemId = R.id.nav_explore
        showTab(TAG_EXPLORE)
        if (!query.isNullOrBlank()) {
            binding.root.post {
                val explore = supportFragmentManager.findFragmentByTag(TAG_EXPLORE) as? ExploreFragment
                explore?.applyExternalSearch(query)
            }
        }
    }

    companion object {
        private const val TAG_EXPLORE = "tab_explore"
        private const val TAG_LIBRARY = "tab_library"
        private const val TAG_HISTORY = "tab_history"
        private const val TAG_SOURCES = "tab_sources"
        private const val STATE_ACTIVE_TAB = "state_active_tab"
    }
}
