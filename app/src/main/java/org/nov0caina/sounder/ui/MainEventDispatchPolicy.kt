/*
 * Copyright (c) 2026 Sounder Project
 * MainEventDispatchPolicy.kt is part of Sounder.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.nov0caina.sounder.ui

import androidx.navigation.NavDirections
import org.nov0caina.sounder.InnerDirections
import org.nov0caina.sounder.list.menu.Menu
import org.nov0caina.sounder.music.PlaylistDecision
import org.nov0caina.sounder.music.PlaylistMessage
import org.nov0caina.sounder.playback.PlaybackDecision
import org.nov0caina.sounder.util.Event
import org.oxycblt.musikr.Playlist

/**
 * Single-owner routing and consumption policy for activity-scoped one-shot navigation and dialog
 * events dispatched from `MainFragment` onto the currently active persistent tab host.
 */
object MainEventDispatchPolicy {

    fun directionsForMenu(menu: Menu): NavDirections =
        when (menu) {
            is Menu.ForSong -> InnerDirections.actionGlobalSongMenu(menu.parcel)
            is Menu.ForAlbum -> InnerDirections.actionGlobalAlbumMenu(menu.parcel)
            is Menu.ForArtist -> InnerDirections.actionGlobalArtistMenu(menu.parcel)
            is Menu.ForGenre -> InnerDirections.actionGlobalGenreMenu(menu.parcel)
            is Menu.ForPlaylist -> InnerDirections.actionGlobalPlaylistMenu(menu.parcel)
            is Menu.ForSelection -> InnerDirections.actionGlobalSelectionMenu(menu.parcel)
        }

    fun directionsForPlaylistDecision(decision: PlaylistDecision): NavDirections? =
        when (decision) {
            is PlaylistDecision.Import -> null
            is PlaylistDecision.Add ->
                InnerDirections.actionGlobalAddToPlaylist(
                    decision.songs.map { it.uid }.toTypedArray()
                )
            is PlaylistDecision.New ->
                InnerDirections.actionGlobalNewPlaylist(
                    decision.songs.map { it.uid }.toTypedArray(),
                    decision.template,
                    decision.reason,
                )
            is PlaylistDecision.Rename ->
                InnerDirections.actionGlobalRenamePlaylist(
                    decision.playlist.uid,
                    decision.template,
                    decision.applySongs.map { it.uid }.toTypedArray(),
                    decision.reason,
                )
            is PlaylistDecision.Export ->
                InnerDirections.actionGlobalExportPlaylist(decision.playlist.uid)
            is PlaylistDecision.Delete ->
                InnerDirections.actionGlobalDeletePlaylist(decision.playlist.uid)
        }

    fun directionsForPlaybackDecision(decision: PlaybackDecision): NavDirections =
        when (decision) {
            is PlaybackDecision.PlayFromArtist ->
                InnerDirections.actionGlobalPlayFromArtist(decision.song.uid)
            is PlaybackDecision.PlayFromGenre ->
                InnerDirections.actionGlobalPlayFromGenre(decision.song.uid)
        }

    fun dispatchMenu(
        event: Event<Menu>,
        isNavReady: Boolean,
        onBeforeNavigate: () -> Unit = {},
        navigate: (NavDirections) -> Unit,
    ): Boolean {
        if (!isNavReady) return false
        val menu = event.consume() ?: return false
        onBeforeNavigate()
        navigate(directionsForMenu(menu))
        return true
    }

    fun dispatchPlaylistDecision(
        event: Event<PlaylistDecision>,
        isNavReady: Boolean,
        onImport: (Playlist?) -> Unit,
        navigate: (NavDirections) -> Unit,
    ): Boolean {
        val pending = event.flow.value ?: return false
        if (pending is PlaylistDecision.Import) {
            val consumed = event.consume() as? PlaylistDecision.Import ?: return false
            onImport(consumed.target)
            return true
        }
        if (!isNavReady) return false
        val consumed = event.consume() ?: return false
        val directions = directionsForPlaylistDecision(consumed) ?: return false
        navigate(directions)
        return true
    }

    fun dispatchPlaylistMessage(
        event: Event<PlaylistMessage>,
        showToast: (Int) -> Unit,
    ): Boolean {
        val message = event.consume() ?: return false
        showToast(message.stringRes)
        return true
    }

    fun dispatchPlaybackDecision(
        event: Event<PlaybackDecision>,
        isNavReady: Boolean,
        navigate: (NavDirections) -> Unit,
    ): Boolean {
        if (!isNavReady) return false
        val decision = event.consume() ?: return false
        navigate(directionsForPlaybackDecision(decision))
        return true
    }
}
