package org.nov0caina.sounder.online.lyrics

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.bottomsheet.BackportBottomSheetBehavior
import com.google.android.material.bottomsheet.BackportBottomSheetDialog
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.DialogLyricsBinding
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.model.LrcLine
import org.nov0caina.sounder.online.model.LyricsResult
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.ui.ViewBindingBottomSheetDialogFragment
import org.nov0caina.sounder.util.NetworkUtil
import org.nov0caina.sounder.util.StorageVolumeHelper
import org.nov0caina.sounder.util.collect
import org.oxycblt.musikr.tag.Name
import timber.log.Timber as L

/**
 * Pure-JVM helpers for binary-searching synced timestamps and enforcing a manual-scroll cooldown.
 */
internal object LyricsSyncPolicy {
    /**
     * Upper-bound O(log N) lookup returning the LAST index `i` where `lines[i].timeMs <= currentMs`,
     * matching `indexOfLast { it.timeMs <= currentMs }` even when duplicate timestamps appear.
     */
    fun findActiveLineIndex(lines: List<LrcLine>, currentMs: Long): Int {
        if (lines.isEmpty()) return -1
        var low = 0
        var high = lines.lastIndex
        var ans = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= currentMs) {
                ans = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return ans
    }
}

internal class LyricsManualScrollCooldown(private val cooldownMs: Long = DEFAULT_COOLDOWN_MS) {
    private var isUserDragging = false
    private var cooldownUntilMs = Long.MIN_VALUE

    fun onUserDragStart() {
        isUserDragging = true
        cooldownUntilMs = Long.MIN_VALUE
    }

    fun onUserScrollSettled(nowMs: Long) {
        isUserDragging = false
        cooldownUntilMs = nowMs + cooldownMs
    }

    fun onPlainTouch(actionMasked: Int, nowMs: Long) {
        when (actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_MOVE -> onUserDragStart()
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> onUserScrollSettled(nowMs)
        }
    }

    fun clear() {
        isUserDragging = false
        cooldownUntilMs = Long.MIN_VALUE
    }

    fun shouldAutoScroll(isAutoScrollEnabled: Boolean, nowMs: Long): Boolean {
        if (!isAutoScrollEnabled || isUserDragging) return false
        return cooldownUntilMs == Long.MIN_VALUE || nowMs >= cooldownUntilMs
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 3500L
    }
}

@AndroidEntryPoint
class LyricsBottomSheetDialogFragment : ViewBindingBottomSheetDialogFragment<DialogLyricsBinding>() {

    @Inject lateinit var lrcLibClient: LrcLibClient
    @Inject lateinit var streamingCacheManager: StreamingCacheManager

    private val playbackModel: PlaybackViewModel by activityViewModels()
    private var lyricLineAdapter: LyricLineAdapter? = null
    private var currentLyricsResult: LyricsResult? = null
    private var isAutoScrollEnabled: Boolean = true
    private var lyricsLoadJob: Job? = null
    private val scrollCooldown = LyricsManualScrollCooldown()
    private var recyclerUserScrolling = false

    private val lyricsScrollListener =
        object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                when (newState) {
                    RecyclerView.SCROLL_STATE_DRAGGING -> {
                        recyclerUserScrolling = true
                        scrollCooldown.onUserDragStart()
                    }
                    RecyclerView.SCROLL_STATE_IDLE -> {
                        if (recyclerUserScrolling) {
                            recyclerUserScrolling = false
                            scrollCooldown.onUserScrollSettled(SystemClock.uptimeMillis())
                        }
                    }
                }
            }
        }

    override fun onCreateBinding(inflater: LayoutInflater): DialogLyricsBinding =
        DialogLyricsBinding.inflate(inflater)

    override fun onStart() {
        super.onStart()
        val dialog = dialog as? BackportBottomSheetDialog ?: return
        dialog.behavior.state = BackportBottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindingCreated(binding: DialogLyricsBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.lyricsAutoscrollToggle.apply {
            isChecked = isAutoScrollEnabled
            setOnCheckedChangeListener { _, isChecked ->
                isAutoScrollEnabled = isChecked
                if (isChecked) {
                    scrollCooldown.clear()
                    val result = currentLyricsResult
                    if (result?.hasSyncedLyrics == true) {
                        val currentMs = playbackModel.positionDs.value * 100
                        val activeIndex =
                            LyricsSyncPolicy.findActiveLineIndex(result.syncedLyrics, currentMs)
                        if (activeIndex >= 0) {
                            scrollToActivePosition(activeIndex, smooth = true, ignoreCooldown = true)
                        }
                    }
                }
            }
        }

        lyricLineAdapter = LyricLineAdapter { position, line ->
            // Tap-to-seek: seek player directly to the selected line's timestamp (in deciseconds)
            scrollCooldown.clear()
            val targetDs = line.timeMs / 100
            playbackModel.seekTo(targetDs)
            lyricLineAdapter?.setActiveLine(position)
            if (isAutoScrollEnabled) {
                scrollToActivePosition(position, smooth = true, ignoreCooldown = true)
            }
        }

        binding.lyricsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = lyricLineAdapter
            (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
            addOnScrollListener(lyricsScrollListener)
            doOnLayout {
                val active = lyricLineAdapter?.activeIndex ?: -1
                if (active >= 0 && isAutoScrollEnabled) {
                    scrollToActivePosition(active, smooth = false, ignoreCooldown = true)
                }
            }
        }

        binding.lyricsPlainScroll.setOnTouchListener { _, event ->
            scrollCooldown.onPlainTouch(event.actionMasked, SystemClock.uptimeMillis())
            false
        }

        collect(playbackModel.song) { song ->
            if (song == null) {
                dismiss()
                return@collect
            }

            val context = requireContext()
            val rawTitle = song.name.resolve(context)
            val rawArtist = song.artists.resolveNames(context)
            val rawAlbum = song.album.name.resolve(context)
            val durationSec = (song.durationMs / 1000).toInt()

            val cleanTitle = LyricsSanitizer.cleanTitle(rawTitle, rawArtist)
            val cleanArtist = LyricsSanitizer.cleanArtist(rawArtist)

            val knownTitle = song.name.raw.takeIf { it.isNotBlank() }
            val knownArtists = song.artists.mapNotNull { artist ->
                (artist.name as? Name.Known)?.raw?.takeIf { it.isNotBlank() }
            }
            val remoteArtistRaw = knownArtists.joinToString(", ")
            val remoteTitle = knownTitle?.let { LyricsSanitizer.cleanTitle(it, remoteArtistRaw) }.orEmpty()
            val remoteArtist = remoteArtistRaw.takeIf { it.isNotBlank() }
                ?.let { LyricsSanitizer.cleanArtist(it) }
                .orEmpty()
            val remoteAlbum = (song.album.name as? Name.Known)?.raw?.takeIf { it.isNotBlank() }

            binding.lyricsSongTitle.text = rawTitle
            binding.lyricsSongArtist.text = rawArtist

            val onlineTrackId = (song as? OnlineSong)?.onlineTrack?.id
            loadLyrics(
                context.applicationContext,
                cleanTitle,
                cleanArtist,
                rawAlbum,
                remoteTitle,
                remoteArtist,
                remoteAlbum,
                durationSec,
                song.uri.path,
                onlineTrackId,
            )
        }

        collect(playbackModel.positionDs) { positionDs ->
            val result = currentLyricsResult ?: return@collect
            if (result.hasSyncedLyrics) {
                val currentMs = positionDs * 100
                val activeIndex = LyricsSyncPolicy.findActiveLineIndex(result.syncedLyrics, currentMs)

                if (activeIndex >= 0) {
                    val changed = lyricLineAdapter?.setActiveLine(activeIndex) == true
                    if (changed) {
                        scrollToActivePosition(activeIndex, smooth = true)
                    }
                }
            } else if (
                result.hasPlainLyrics &&
                    scrollCooldown.shouldAutoScroll(isAutoScrollEnabled, SystemClock.uptimeMillis())
            ) {
                val durationMs = playbackModel.song.value?.durationMs ?: 0L
                if (durationMs > 0) {
                    val progress = (positionDs * 100).toFloat() / durationMs.toFloat()
                    val maxScroll = binding.lyricsPlainText.height - binding.lyricsPlainScroll.height
                    if (maxScroll > 0) {
                        val targetY = (maxScroll * progress).toInt().coerceAtLeast(0)
                        binding.lyricsPlainScroll.smoothScrollTo(0, targetY)
                    }
                }
            }
        }
    }

    private fun scrollToActivePosition(
        position: Int,
        smooth: Boolean = true,
        ignoreCooldown: Boolean = false,
    ) {
        if (ignoreCooldown) {
            if (!isAutoScrollEnabled) return
        } else if (
            !scrollCooldown.shouldAutoScroll(isAutoScrollEnabled, SystemClock.uptimeMillis())
        ) {
            return
        }
        val recycler = binding?.lyricsRecycler ?: return
        val layoutManager = recycler.layoutManager as? LinearLayoutManager ?: return
        val adapter = lyricLineAdapter ?: return
        if (position !in 0 until adapter.itemCount) return

        if (recycler.height <= 0) {
            recycler.post { scrollToActivePosition(position, smooth) }
            return
        }

        // Avoid fighting user gesture when user is actively dragging
        if (recycler.scrollState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING) {
            return
        }

        val targetY = (recycler.height * 0.35f).toInt().coerceAtLeast(0)
        val child = layoutManager.findViewByPosition(position)

        if (child != null && smooth) {
            val dy = child.top - targetY
            if (kotlin.math.abs(dy) > 4) {
                recycler.smoothScrollBy(0, dy)
            }
        } else if (smooth) {
            val firstVisible = layoutManager.findFirstVisibleItemPosition()
            val distance = kotlin.math.abs(position - firstVisible)
            if (distance in 1..8) {
                val context = context ?: return
                val scroller = object : LinearSmoothScroller(context) {
                    override fun getVerticalSnapPreference(): Int = SNAP_TO_START
                    override fun calculateDtToFit(
                        viewStart: Int,
                        viewEnd: Int,
                        boxStart: Int,
                        boxEnd: Int,
                        snapPreference: Int
                    ): Int {
                        return (boxStart + targetY) - viewStart
                    }
                }
                scroller.targetPosition = position
                layoutManager.startSmoothScroll(scroller)
            } else {
                layoutManager.scrollToPositionWithOffset(position, targetY)
            }
        } else {
            layoutManager.scrollToPositionWithOffset(position, targetY)
        }
    }

    private fun loadLyrics(
        appContext: Context,
        cleanTitle: String,
        cleanArtist: String,
        album: String?,
        remoteTitle: String,
        remoteArtist: String,
        remoteAlbum: String?,
        durationSec: Int,
        path: String?,
        onlineTrackId: String? = null,
    ) {
        lyricsLoadJob?.cancel()
        lyricsLoadJob = null
        currentLyricsResult = null
        scrollCooldown.clear()
        recyclerUserScrolling = false
        lyricLineAdapter?.submitList(emptyList())

        val binding = requireBinding()
        binding.lyricsProgress.isVisible = true
        binding.lyricsRecycler.isVisible = false
        binding.lyricsPlainScroll.isVisible = false
        binding.lyricsEmptyState.isVisible = false

        lyricsLoadJob =
            viewLifecycleOwner.lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    // 1. Check local offline LRC file first across storage volumes
                    checkOfflineLrcFile(appContext, cleanArtist, cleanTitle, album, path)
                        // 2. Check rotating streaming cache lyrics (zero-network offline parity)
                        ?: onlineTrackId?.let { streamingCacheManager.getCachedLyrics(it) }
                        // 3. Fetch from progressive LrcLib network client only when metadata is known
                        ?: if (remoteTitle.isNotBlank() && remoteArtist.isNotBlank()) {
                            lrcLibClient.getLyrics(remoteTitle, remoteArtist, remoteAlbum, durationSec)
                        } else {
                            LyricsResult()
                        }
                }

                val activeBinding = this@LyricsBottomSheetDialogFragment.binding ?: return@launch
                currentLyricsResult = result
                activeBinding.lyricsProgress.isVisible = false

                when {
                    result.hasSyncedLyrics -> {
                        lyricLineAdapter?.submitList(result.syncedLyrics)
                        activeBinding.lyricsRecycler.isVisible = true
                        activeBinding.lyricsPlainScroll.isVisible = false
                        activeBinding.lyricsEmptyState.isVisible = false

                        // Immediately jump to current playback position on load
                        val currentMs = playbackModel.positionDs.value * 100
                        val activeIndex =
                            LyricsSyncPolicy.findActiveLineIndex(result.syncedLyrics, currentMs)
                        if (activeIndex >= 0) {
                            lyricLineAdapter?.setActiveLine(activeIndex)
                            if (isAutoScrollEnabled) {
                                activeBinding.lyricsRecycler.post {
                                    scrollToActivePosition(
                                        activeIndex,
                                        smooth = false,
                                        ignoreCooldown = true,
                                    )
                                }
                            } else {
                                activeBinding.lyricsRecycler.scrollToPosition(activeIndex)
                            }
                        }
                    }
                    result.hasPlainLyrics -> {
                        activeBinding.lyricsPlainText.text = result.plainLyrics
                        activeBinding.lyricsPlainScroll.isVisible = true
                        activeBinding.lyricsRecycler.isVisible = false
                        activeBinding.lyricsEmptyState.isVisible = false
                    }
                    result.isInstrumental -> {
                        activeBinding.lyricsEmptyState.text = getString(R.string.lyrics_instrumental)
                        activeBinding.lyricsEmptyState.isVisible = true
                        activeBinding.lyricsRecycler.isVisible = false
                        activeBinding.lyricsPlainScroll.isVisible = false
                    }
                    else -> {
                        val isOffline = !NetworkUtil.isConnected(appContext)
                        activeBinding.lyricsEmptyState.text = if (isOffline) {
                            getString(R.string.lyrics_offline)
                        } else {
                            getString(R.string.lyrics_none)
                        }
                        activeBinding.lyricsEmptyState.isVisible = true
                        activeBinding.lyricsRecycler.isVisible = false
                        activeBinding.lyricsPlainScroll.isVisible = false
                    }
                }
            }
    }

    private fun checkOfflineLrcFile(
        context: Context,
        artist: String,
        title: String,
        album: String?,
        path: String?
    ): LyricsResult? {
        // 1. Sibling of audio file if path is a local file
        if (!path.isNullOrBlank() && path.startsWith("/")) {
            try {
                val file = File(path)
                val siblingLrc = File(file.parentFile, "${file.nameWithoutExtension}.lrc")
                readLrcFile(siblingLrc)?.let { return it }
            } catch (e: Exception) {
                L.w(e, "Error checking sibling LRC for %s", path)
            }
        }

        // 2. Check all storage directories (Internal and SD card)
        val candidateBaseDirs = mutableListOf<File>()
        candidateBaseDirs.add(StorageVolumeHelper.getInternalSounderDir())
        StorageVolumeHelper.getSdCardSounderDir(context)?.let { candidateBaseDirs.add(it) }

        val sanitizedArtist = sanitizeFileName(artist)
        val sanitizedTitle = sanitizeFileName(title)
        val baseFileName = "$sanitizedArtist - $sanitizedTitle"

        val candidateSubPaths = mutableListOf<String>()
        // Structured: <Artist>/<Album>/<Artist - Title>.lrc
        if (!album.isNullOrBlank()) {
            val sanitizedAlbum = sanitizeFileName(album)
            candidateSubPaths.add("$sanitizedArtist/$sanitizedAlbum/$baseFileName.lrc")
            candidateSubPaths.add("$sanitizedArtist/$sanitizedAlbum/$sanitizedTitle.lrc")
        }
        // Structured: <Artist>/<Artist - Title>.lrc
        candidateSubPaths.add("$sanitizedArtist/$baseFileName.lrc")
        candidateSubPaths.add("$sanitizedArtist/$sanitizedTitle.lrc")
        // Flat fallback: <BaseDir>/<Artist - Title>.lrc
        candidateSubPaths.add("$baseFileName.lrc")
        candidateSubPaths.add("$sanitizedTitle.lrc")

        for (baseDir in candidateBaseDirs) {
            for (subPath in candidateSubPaths) {
                val candidateFile = File(baseDir, subPath)
                readLrcFile(candidateFile)?.let { return it }
            }
        }

        return null
    }

    private fun readLrcFile(file: File): LyricsResult? {
        if (!file.exists() || !file.canRead() || file.length() == 0L) return null
        return try {
            val content = file.readText()
            val lines = LrcParser.parse(content)
            if (lines.isNotEmpty()) {
                LyricsResult(syncedLyrics = lines)
            } else if (content.isNotBlank()) {
                LyricsResult(plainLyrics = content)
            } else {
                null
            }
        } catch (e: Exception) {
            L.w(e, "Failed to read offline LRC file at %s", file.absolutePath)
            null
        }
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()
    }

    override fun onDestroyBinding(binding: DialogLyricsBinding) {
        super.onDestroyBinding(binding)
        lyricsLoadJob?.cancel()
        lyricsLoadJob = null
        currentLyricsResult = null
        scrollCooldown.clear()
        recyclerUserScrolling = false
        binding.lyricsRecycler.removeOnScrollListener(lyricsScrollListener)
        binding.lyricsPlainScroll.setOnTouchListener(null)
        binding.lyricsRecycler.adapter = null
        lyricLineAdapter = null
    }
}

