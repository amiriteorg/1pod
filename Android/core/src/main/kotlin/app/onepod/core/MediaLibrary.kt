package app.onepod.core

import kotlinx.serialization.Serializable

// The phone's own music library. On the iPhone this is MediaLibrary.swift and the iTunes library;
// on Android it is the media store, read by the app.

/** Identifies a playlist from the phone's own music library on the navigation stack. */
@Serializable
data class MediaLibraryPlaylistRef(val id: String, val title: String)
