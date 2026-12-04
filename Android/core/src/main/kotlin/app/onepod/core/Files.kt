package app.onepod.core

// Ported from Native/OnePodCore/Sources/OnePodCore/Files.swift.

internal val pictureEndings = setOf("jpg", "jpeg", "jpe", "jfif", "png", "webp", "gif", "bmp", "tif", "tiff", "heic", "avif")

private val discFolder = Regex("^(cd|disc|disk|dvd|lp|vinyl|side)[ ._-]*([0-9]{1,2}|[a-h])$", RegexOption.IGNORE_CASE)

/** True for a folder that is one disc of an album: "CD1", "Disc 2", "Disk 01", "Side A". */
internal fun isDiscFolder(name: String): Boolean = discFolder.containsMatchIn(name)
