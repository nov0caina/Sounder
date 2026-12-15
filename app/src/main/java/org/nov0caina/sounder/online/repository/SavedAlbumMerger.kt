package org.nov0caina.sounder.online.repository

import android.net.Uri
import org.nov0caina.sounder.online.db.SavedAlbumTrackEntity
import org.nov0caina.sounder.online.db.SavedAlbumWithTracks
import org.nov0caina.sounder.online.model.AlbumDownloadCoverage
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.SavedLibraryAlbum
import org.nov0caina.sounder.util.SongMatcher
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Disc
import org.oxycblt.musikr.tag.Name

/**
 * Pure semantic merger that unifies local/downloaded [Album]s from Musikr with persisted
 * [SavedAlbumWithTracks] records without injecting un-downloaded tracks into global song/artist tabs.
 */
object SavedAlbumMerger {

    private class IndexedLocalAlbum(
        val album: Album,
        val uidStr: String,
        val normArtists: List<String>,
        val joinedNormArtists: String,
    )

    private class IndexedLocalSong(
        val song: Song,
        val uidStr: String,
        val normArtist: String,
    )

    fun merge(
        localAlbums: Collection<Album>,
        savedAlbums: List<SavedAlbumWithTracks>,
        uriParser: (String) -> Uri = Uri::parse,
    ): List<Album> {
        if (savedAlbums.isEmpty()) {
            return localAlbums.toList()
        }

        val localByTitle = HashMap<String, MutableList<IndexedLocalAlbum>>(localAlbums.size)
        for (local in localAlbums) {
            val normTitle = SongMatcher.normalizeTitle((local.name as? Name.Known)?.raw)
            if (normTitle.isEmpty()) continue
            val rawArtists = local.artists.mapNotNull { (it.name as? Name.Known)?.raw }
            val normArtists = rawArtists.map { SongMatcher.normalizeArtist(it) }
            val joinedNorm =
                if (rawArtists.isEmpty()) {
                    ""
                } else {
                    SongMatcher.normalizeArtist(rawArtists.joinToString(", "))
                }
            localByTitle
                .getOrPut(normTitle) { ArrayList(1) }
                .add(IndexedLocalAlbum(local, local.uid.toString(), normArtists, joinedNorm))
        }

        val matchedLocalUids = HashSet<String>(savedAlbums.size)
        val result = ArrayList<Album>(localAlbums.size + savedAlbums.size)

        for (saved in savedAlbums) {
            val matchedLocal = findMatchingLocalAlbum(localByTitle, saved, matchedLocalUids)
            if (matchedLocal == null) {
                result.add(SavedLibraryAlbum.standalone(saved, uriParser))
            } else {
                matchedLocalUids.add(matchedLocal.uidStr)
                result.add(mergeLocalAndSaved(matchedLocal.album, saved, uriParser))
            }
        }

        for (local in localAlbums) {
            if (local.uid.toString() !in matchedLocalUids) {
                result.add(local)
            }
        }

        return result
    }

    private fun findMatchingLocalAlbum(
        localByTitle: Map<String, List<IndexedLocalAlbum>>,
        saved: SavedAlbumWithTracks,
        alreadyMatchedUids: Set<String>,
    ): IndexedLocalAlbum? {
        val savedTitle = SongMatcher.normalizeTitle(saved.album.title)
        if (savedTitle.isEmpty()) return null
        val candidates = localByTitle[savedTitle] ?: return null
        val savedArtist = SongMatcher.normalizeArtist(saved.album.artist)

        return candidates.firstOrNull { candidate ->
            if (candidate.uidStr in alreadyMatchedUids) return@firstOrNull false
            if (savedArtist.isEmpty() || candidate.normArtists.isEmpty()) return@firstOrNull true
            val joinedNorm = candidate.joinedNormArtists
            if (
                joinedNorm == savedArtist ||
                    joinedNorm.contains(savedArtist) ||
                    savedArtist.contains(joinedNorm)
            ) {
                return@firstOrNull true
            }
            candidate.normArtists.any { norm ->
                norm.isNotEmpty() &&
                    (norm == savedArtist ||
                        norm.contains(savedArtist) ||
                        savedArtist.contains(norm))
            }
        }
    }

    private sealed interface MergedTrackSlot {
        data class Local(val song: Song) : MergedTrackSlot
        data class Online(val entity: SavedAlbumTrackEntity) : MergedTrackSlot
    }

    private fun mergeLocalAndSaved(
        localAlbum: Album,
        saved: SavedAlbumWithTracks,
        uriParser: (String) -> Uri,
    ): SavedLibraryAlbum {
        val entity = saved.album
        val yearInt = entity.year?.trim()?.take(4)?.toIntOrNull()
        val orderedSavedTracks = saved.orderedTracks()
        val localSongs = localAlbum.songs
        val localSongsByTitle = HashMap<String, MutableList<IndexedLocalSong>>(localSongs.size)
        for (local in localSongs) {
            val normTitle = SongMatcher.normalizeTitle(local.name.raw)
            if (normTitle.isEmpty()) continue
            val artistsStr =
                local.artists.mapNotNull { (it.name as? Name.Known)?.raw }.joinToString(", ")
            localSongsByTitle
                .getOrPut(normTitle) { ArrayList(1) }
                .add(IndexedLocalSong(local, local.uid.toString(), SongMatcher.normalizeArtist(artistsStr)))
        }

        val usedLocalUids = HashSet<String>(localSongs.size)
        val slots = ArrayList<MergedTrackSlot>(maxOf(localSongs.size, orderedSavedTracks.size))
        var hasLocal = false
        var hasOnline = false

        for (trackEntity in orderedSavedTracks) {
            val normSavedTitle = SongMatcher.normalizeTitle(trackEntity.title)
            val candidates = if (normSavedTitle.isNotEmpty()) localSongsByTitle[normSavedTitle] else null
            var matchedLocal: IndexedLocalSong? = null
            if (!candidates.isNullOrEmpty()) {
                val normSavedArtist = SongMatcher.normalizeArtist(trackEntity.artist)
                matchedLocal =
                    candidates.firstOrNull { c ->
                        c.uidStr !in usedLocalUids &&
                            (normSavedArtist.isEmpty() ||
                                c.normArtist.isEmpty() ||
                                c.normArtist == normSavedArtist ||
                                c.normArtist.contains(normSavedArtist) ||
                                normSavedArtist.contains(c.normArtist))
                    } ?: candidates.firstOrNull { it.uidStr !in usedLocalUids }
            }
            if (matchedLocal != null) {
                usedLocalUids.add(matchedLocal.uidStr)
                slots.add(MergedTrackSlot.Local(matchedLocal.song))
                hasLocal = true
            } else {
                slots.add(MergedTrackSlot.Online(trackEntity))
                hasOnline = true
            }
        }

        for (local in localSongs) {
            if (local.uid.toString() !in usedLocalUids) {
                slots.add(MergedTrackSlot.Local(local))
                hasLocal = true
            }
        }

        val coverage = when {
            hasLocal && !hasOnline -> AlbumDownloadCoverage.DOWNLOADED
            hasLocal && hasOnline -> AlbumDownloadCoverage.PARTIAL
            else -> AlbumDownloadCoverage.ONLINE_ONLY
        }

        return SavedLibraryAlbum.merged(
            localAlbum = localAlbum,
            saved = saved,
            coverage = coverage,
            mergedSongsBuilder = { selfProvider ->
                slots.map { slot ->
                    when (slot) {
                        is MergedTrackSlot.Local -> slot.song
                        is MergedTrackSlot.Online -> {
                            val t = slot.entity
                            OnlineSong(
                                onlineTrack = t.toOnlineTrack(
                                    albumTitle = entity.title,
                                    albumArtistId = entity.artistId,
                                    albumYear = yearInt,
                                    albumCoverUrl = entity.coverUrl,
                                ),
                                uri = uriParser("https://www.youtube.com/watch?v=${t.trackId}"),
                                track = t.trackIndex,
                                disc = t.discNumber?.let { Disc(it, null) },
                                parentAlbumProvider = selfProvider,
                            )
                        }
                    }
                }
            },
        )
    }
}
