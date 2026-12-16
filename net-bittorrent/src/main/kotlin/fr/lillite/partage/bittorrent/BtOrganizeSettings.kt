package fr.lillite.partage.bittorrent

import kotlinx.serialization.Serializable

/**
 * Organisation of the BitTorrent downloads (lot 3a, LC-1 to LC-21). Folders, rules, suffix and
 * end actions are off or empty by default, so that a torrent is placed and kept as before until a
 * choice is made on the « Organisation » page. On by default, as the project wants every useful
 * source and help at its maximum: the magnet « xs= » and « as= » links of a public torrent (more
 * sources, never for a private one), the gallery announce of finished files and the warnings
 * about fakes. Folders are absolute paths chosen with the folder picker, never typed.
 */
@Serializable
data class BtOrganizeSettings(
    /** LC-2: downloads in progress go to this folder, and move to their final folder once complete (empty = straight to the final folder). */
    val incompleteFolder: String = "",
    /** LC-4: files whose path matches one of these patterns (« *.exe », « sample/ », « *.txt »…) are not downloaded. */
    val excludePatterns: List<String> = emptyList(),
    /** LC-5: files not yet complete carry the « .!pp » suffix, removed as soon as each one is complete. */
    val partSuffix: Boolean = false,
    /** LC-6: a copy of each added .torrent is written to this folder (empty = no copy). */
    val copyTorrentOnAdd: String = "",
    /** LC-6: a copy of the .torrent of each finished download is written to this folder (empty = no copy). */
    val copyTorrentOnFinish: String = "",
    /** LC-7: finished files are announced to the gallery and music players (Android media scanner). */
    val mediaScan: Boolean = true,
    /** LC-8: what happens to a torrent once its download is complete (a rule or the torrent can choose otherwise). */
    val finishAction: EndAction = EndAction.NOTHING,
    /** LC-10: what happens once every download is done. */
    val allDone: AllDone.Mode = AllDone.Mode.NOTHING,
    /** LC-10: « done » also waits for the end of sharing. */
    val allDoneIncludesSeeding: Boolean = false,
    /** LC-11: when a newly added torrent stops by itself (the add screen can choose otherwise). */
    val stopCondition: StopCondition = StopCondition.NONE,
    /** LC-20: a complete torrent with no upload for this many minutes reaches its sharing limit (0 = never). */
    val inactiveSeedMinutes: Int = 0,
    /** LC-20: what happens when a sharing limit (ratio, time, inactivity) is reached. */
    val limitAction: EndAction = EndAction.PAUSE,
    /** LC-1: folders watched for new .torrent and .magnet files. */
    val watchFolders: List<String> = emptyList(),
    /** LC-1: a watched file is deleted once added (otherwise it is renamed « .added »). */
    val watchDelete: Boolean = false,
    /** LC-1: seconds between two looks at the watched folders (15 to 3 600). */
    val watchSeconds: Int = 30,
    /** LC-3: final folder of each category (category name to folder; « Films/HD » is a sub-category). */
    val categoryFolders: Map<String, String> = emptyMap(),
    /** LC-3: changing the category of a torrent moves its files to that category's folder. */
    val moveOnCategoryChange: Boolean = true,
    /** LC-9: rules applied at the add, in order. */
    val rules: List<BtRule> = emptyList(),
    /** LC-13: named sets of add choices, offered on the add screen. */
    val presets: List<BtAddPreset> = emptyList(),
    /** LC-12: the add screen warns about names and files typical of fakes (executable in a video, password archive…). */
    val fakeWarnings: Boolean = true,
    /** LC-14: a magnet's « xs= » link to its .torrent is fetched (HTTPS only, 10 Mo at most, never for a private torrent). */
    val magnetExactSource: Boolean = true,
    /** LC-14: a magnet's « as= » links are added as web seeds (never for a private torrent). */
    val magnetWebSeeds: Boolean = true,
) {
    /** LC-20: a sharing limit leads to something else than a pause (then the app checks the general limits itself). */
    val customLimitAction: Boolean get() = limitAction != EndAction.PAUSE && limitAction != EndAction.NOTHING
}

/** LC-13: a named set of add choices. Null fields keep the general setting. */
@Serializable
data class BtAddPreset(
    /** Name shown on the add screen. */
    val name: String,
    /** Download folder (empty = the general one). */
    val folder: String = "",
    /** Category given to the torrent. */
    val category: String = "",
    /** Tags given to the torrent. */
    val tags: Set<String> = emptySet(),
    /** Download in order. */
    val sequential: Boolean = false,
    /** Added paused. */
    val startPaused: Boolean = false,
    /** First and last pieces first (null = the general setting). */
    val firstLast: Boolean? = null,
    /** Download limit in Kio/s (0 = none of its own). */
    val downloadLimitKib: Int = 0,
    /** Upload limit in Kio/s (0 = none of its own). */
    val uploadLimitKib: Int = 0,
    /** Ratio to reach (null = the general setting). */
    val ratioTarget: Float? = null,
    /** Minutes of sharing once complete (null = the general setting). */
    val seedMinutes: Int? = null,
    /** When the torrent stops by itself (null = the general setting). */
    val stopCondition: StopCondition? = null,
    /** What happens once complete (null = the general setting). */
    val endAction: EndAction? = null,
) {
    /** The add options with this preset's choices on top. */
    fun applyTo(o: AddOptions): AddOptions = o.copy(
        savePath = folder.ifBlank { null } ?: o.savePath,
        category = category.ifBlank { o.category },
        tags = o.tags + tags,
        sequential = o.sequential || sequential,
        startPaused = o.startPaused || startPaused,
        firstLast = firstLast ?: o.firstLast,
        downloadLimit = if (downloadLimitKib > 0) downloadLimitKib.coerceAtMost(Int.MAX_VALUE / 1024) * 1024 else o.downloadLimit,
        uploadLimit = if (uploadLimitKib > 0) uploadLimitKib.coerceAtMost(Int.MAX_VALUE / 1024) * 1024 else o.uploadLimit,
        ratioTarget = ratioTarget ?: o.ratioTarget,
        seedMinutes = seedMinutes ?: o.seedMinutes,
        stopCondition = stopCondition ?: o.stopCondition,
        endAction = endAction ?: o.endAction,
    )
}
