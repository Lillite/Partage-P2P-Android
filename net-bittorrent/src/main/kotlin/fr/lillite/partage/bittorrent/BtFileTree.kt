package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts

/**
 * The files of a torrent as folders (lot 1b): at the add window and in the detail (LB-1, LB-15,
 * LB-16, LB-20, LB-28). Pure: built from paths and sizes, nothing read from the engine here.
 */
object BtFileTree {
    /** One file, wherever it comes from (a preview before the add, or a running torrent). */
    data class Leaf(
        val index: Int,
        val path: String,
        val size: Long,
        val done: Long = 0,
        val priority: FilePriority = FilePriority.NORMAL,
        /** Copies of the file in the swarm (lowest over its pieces), -1 when unknown. */
        val availability: Float = -1f,
    ) {
        val name: String get() = path.substringAfterLast('/')
        val progress: Float get() = if (size <= 0) 1f else (done.toFloat() / size).coerceIn(0f, 1f)
    }

    /** A folder: everything below it, counted once. */
    data class Folder(
        val path: String,
        val folders: List<Folder>,
        val files: List<Leaf>,
    ) {
        val name: String get() = path.substringAfterLast('/')
        val all: List<Leaf> by lazy { files + folders.flatMap { it.all } }
        val size: Long by lazy { all.sumOf { it.size } }
        val done: Long by lazy { all.sumOf { it.done } }
        val wantedSize: Long by lazy { all.filter { it.priority != FilePriority.SKIP }.sumOf { it.size } }
        val indices: List<Int> by lazy { all.map { it.index } }

        /** All wanted, none, or some (the folder's box shows a dash). */
        val check: Check by lazy {
            val wanted = all.count { it.priority != FilePriority.SKIP }
            when (wanted) {
                0 -> Check.NONE
                all.size -> Check.ALL
                else -> Check.SOME
            }
        }

        /** The priority shared by every file, or null when they differ. */
        val priority: FilePriority? by lazy { all.map { it.priority }.distinct().singleOrNull() }
    }

    enum class Check { ALL, SOME, NONE }

    enum class Sort(private val labelKey: String) {
        NAME("bt.btFileTree.nom"),
        SIZE("bt.btFileTree.taille"),
        PROGRESS("bt.sort.progress.label"),
        PRIORITY("bt.btFileTree.priorite"),
        TORRENT("bt.btFileTree.ordreTorrent"),
        ;

        val label: String get() = Texts.get(labelKey)
    }

    /** File kinds for the add window's filter. */
    enum class Kind(private val labelKey: String, val extensions: Set<String>) {
        VIDEO("bt.btFileTree.video", setOf("mkv", "mp4", "avi", "mov", "wmv", "m4v", "webm", "ts", "m2ts", "mpg", "mpeg", "flv", "ogv", "3gp", "vob")),
        AUDIO("bt.kind.audio.label", setOf("mp3", "flac", "ogg", "opus", "m4a", "aac", "wav", "wma", "ape", "alac", "mka", "dsf", "dff", "wv")),
        IMAGE("bt.kind.image.label", setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "tif", "tiff", "heic", "avif", "svg", "raw", "cr2", "nef")),
        TEXT("bt.kind.text.label", setOf("txt", "nfo", "srt", "ass", "ssa", "sub", "idx", "vtt", "pdf", "epub", "mobi", "azw3", "cbz", "cbr", "doc", "docx", "odt", "md", "htm", "html", "sfv", "md5", "cue", "log")),
        ARCHIVE("bt.kind.archive.label", setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst", "iso", "img", "dmg", "cab", "lha", "lzh")),
        OTHER("bt.kind.other.label", emptySet()),
        ;
        val label: String get() = Texts.get(labelKey)

        companion object {
            fun of(path: String): Kind {
                val ext = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
                // split archives: name.r00, name.part01.rar, name.001
                if (ext.matches(Regex("""r\d\d|\d{3}"""))) return ARCHIVE
                return entries.firstOrNull { ext in it.extensions } ?: OTHER
            }
        }
    }

    /** Builds the tree under a nameless root; a torrent of one folder has that folder as only child. */
    fun build(leaves: List<Leaf>): Folder {
        class Node(val path: String) {
            val folders = LinkedHashMap<String, Node>()
            val files = ArrayList<Leaf>()
            fun freeze(): Folder = Folder(path, folders.values.map { it.freeze() }, files)
        }
        val root = Node("")
        for (f in leaves) {
            val parts = f.path.split('/').filter { it.isNotEmpty() }
            var node = root
            for (p in parts.dropLast(1)) {
                node = node.folders.getOrPut(p) { Node(if (node.path.isEmpty()) p else node.path + "/" + p) }
            }
            node.files += f
        }
        return root.freeze()
    }

    /** One line of the tree as the screen draws it. */
    data class Row(val depth: Int, val folder: Folder?, val file: Leaf?) {
        val key: String get() = folder?.let { "d:" + it.path } ?: "f:" + file!!.index
    }

    /**
     * The visible lines: folders open in [expanded], sorted by [sort] (folders first), and only
     * files matching [query] (name, case ignored) and [kinds] (empty = every kind). A folder
     * with no matching file below it is left out while filtering.
     */
    @Suppress("CyclomaticComplexMethod") // one walk: filter, sort and open folders together
    fun rows(root: Folder, expanded: Set<String>, sort: Sort = Sort.TORRENT, query: String = "", kinds: Set<Kind> = emptySet()): List<Row> {
        val q = query.trim()
        val filtering = q.isNotEmpty() || kinds.isNotEmpty()
        fun matches(f: Leaf) = (q.isEmpty() || f.path.contains(q, ignoreCase = true)) && (kinds.isEmpty() || Kind.of(f.path) in kinds)
        val out = ArrayList<Row>()
        fun walk(folder: Folder, depth: Int) {
            for (d in sortFolders(folder.folders, sort)) {
                if (filtering && d.all.none(::matches)) continue
                out += Row(depth, d, null)
                // while filtering every matching folder opens, so that nothing found is hidden
                if (filtering || d.path in expanded) walk(d, depth + 1)
            }
            for (f in sortFiles(folder.files, sort)) if (matches(f)) out += Row(depth, null, f)
        }
        walk(root, 0)
        return out
    }

    /** The flat list (« Arbre » turned off), sorted the same way. */
    fun flat(leaves: List<Leaf>, sort: Sort = Sort.TORRENT, query: String = "", kinds: Set<Kind> = emptySet()): List<Leaf> {
        val q = query.trim()
        return sortFiles(leaves.filter { (q.isEmpty() || it.path.contains(q, true)) && (kinds.isEmpty() || Kind.of(it.path) in kinds) }, sort)
    }

    private fun sortFiles(files: List<Leaf>, sort: Sort): List<Leaf> = when (sort) {
        Sort.TORRENT -> files.sortedBy { it.index }
        Sort.NAME -> files.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        Sort.SIZE -> files.sortedByDescending { it.size }
        Sort.PROGRESS -> files.sortedByDescending { it.progress }
        Sort.PRIORITY -> files.sortedByDescending { it.priority.value }
    }

    private fun sortFolders(folders: List<Folder>, sort: Sort): List<Folder> = when (sort) {
        Sort.TORRENT -> folders.sortedBy { it.indices.minOrNull() ?: Int.MAX_VALUE }
        Sort.NAME -> folders.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        Sort.SIZE -> folders.sortedByDescending { it.size }
        Sort.PROGRESS -> folders.sortedByDescending { if (it.size <= 0) 1f else it.done.toFloat() / it.size }
        Sort.PRIORITY -> folders.sortedByDescending { it.priority?.value ?: -1 }
    }

    /** Every folder path, for « tout ouvrir ». */
    fun allFolders(root: Folder): Set<String> {
        val out = HashSet<String>()
        fun walk(f: Folder) { f.folders.forEach { out += it.path; walk(it) } }
        walk(root)
        return out
    }

    /** New priorities after setting [priority] on every file below [folder] (LB-15). */
    fun withFolderPriority(current: List<FilePriority>, folder: Folder, priority: FilePriority): List<FilePriority> {
        val out = current.toMutableList()
        for (i in folder.indices) if (i in out.indices) out[i] = priority
        return out
    }

    /** Ticking a folder's box: all its files wanted (keeping a priority already set) or all skipped. */
    fun withFolderChecked(current: List<FilePriority>, folder: Folder, wanted: Boolean): List<FilePriority> {
        val out = current.toMutableList()
        for (i in folder.indices) {
            if (i in out.indices) out[i] = if (!wanted) FilePriority.SKIP else if (out[i] == FilePriority.SKIP) FilePriority.NORMAL else out[i]
        }
        return out
    }

    /**
     * Copies of each file in the swarm (LB-28): the lowest availability over the pieces the file
     * covers. [availability] is libtorrent's piece_availability (peers holding each piece); a
     * piece we have counts one more copy, as libtorrent's distributed copies do.
     */
    fun fileAvailability(spans: List<FileSpan>, pieceLength: Int, availability: IntArray, have: (Int) -> Boolean): FloatArray {
        val out = FloatArray(spans.size) { -1f }
        if (pieceLength <= 0 || availability.isEmpty()) return out
        for ((i, f) in spans.withIndex()) {
            val first = (f.offset / pieceLength).toInt()
            val last = ((f.offset + f.size - 1) / pieceLength).toInt().coerceAtMost(availability.size - 1)
            out[i] = when {
                f.size <= 0 -> 0f
                first > last -> -1f
                else -> (first..last).minOf { p -> availability[p] + if (have(p)) 1 else 0 }.toFloat()
            }
        }
        return out
    }
}

/**
 * The add window's « Disposition du contenu » (LB-2, LB-3), as in qBittorrent: keep the torrent's
 * layout, put everything in a folder named after the torrent, or take the files out of their
 * single top folder. Gives the renames to apply, file index to new path in the torrent.
 */
object BtLayout {
    enum class Mode(private val labelKey: String) {
        ORIGINAL("bt.mode.original.label"),
        SUBFOLDER("bt.btFileTree.creerSousDossier"),
        NO_SUBFOLDER("bt.btFileTree.sousDossier"),
        ;

        val label: String get() = Texts.get(labelKey)
    }

    /** The torrent's single top folder, or null when the files are not all under one folder. */
    fun rootFolder(paths: List<String>): String? {
        if (paths.isEmpty()) return null
        val tops = paths.map { if ('/' in it) it.substringBefore('/') else null }
        return tops.first()?.takeIf { t -> tops.all { it == t } }
    }

    /**
     * Renames for [name] (the torrent's new name, blank = unchanged) and [mode]. Pad files keep
     * their path: libtorrent places them itself. Nothing changes when nothing is asked.
     */
    fun renames(paths: List<String>, pad: List<Boolean>, originalName: String, name: String, mode: Mode): Map<Int, String> {
        val wantedName = BtRename.clean(name).ifEmpty { originalName }
        val root = rootFolder(paths.filterIndexed { i, _ -> !pad.getOrElse(i) { false } })
        val out = LinkedHashMap<Int, String>()
        for ((i, p) in paths.withIndex()) {
            if (pad.getOrElse(i) { false }) continue
            val inner = if (root != null) p.substringAfter('/') else p
            val target = when (mode) {
                Mode.NO_SUBFOLDER -> if (root != null) inner else renameSingle(p, paths.size, wantedName, originalName)
                Mode.SUBFOLDER -> if (root != null) "$wantedName/$inner" else "${stem(wantedName)}/${renameSingle(p, paths.size, wantedName, originalName)}"
                Mode.ORIGINAL -> if (root != null) "$wantedName/$inner" else renameSingle(p, paths.size, wantedName, originalName)
            }
            if (target != p) out[i] = target
        }
        return out
    }

    /** A torrent of one file at the top: its new name is the torrent's name. */
    private fun renameSingle(path: String, count: Int, wanted: String, original: String): String =
        if (count == 1 && wanted != original) wanted else path

    private fun stem(n: String): String = n.substringBeforeLast('.', n).ifEmpty { n }

    /** Where the data will land, for the preview under the choice. */
    fun preview(savePath: String, paths: List<String>, pad: List<Boolean>, originalName: String, name: String, mode: Mode): String {
        val real = paths.filterIndexed { i, _ -> !pad.getOrElse(i) { false } }
        // without its top folder the files land straight in the folder chosen
        if (mode == Mode.NO_SUBFOLDER && real.size > 1 && rootFolder(real) != null) return savePath.trimEnd('/') + "/"
        val first = paths.indices.firstOrNull { !pad.getOrElse(it) { false } } ?: return savePath
        val p = renames(paths, pad, originalName, name, mode)[first] ?: paths[first]
        val top = if ('/' in p) p.substringBefore('/') + "/" else p
        return savePath.trimEnd('/') + "/" + top
    }
}

/** Renaming files and folders inside a torrent (LB-16, LB-23): checks and batch plans. */
object BtRename {
    /**
     * A name typed by the user, made safe: no slash, no control character, no « . » or « .. »,
     * none of the characters a FAT or exFAT memory card refuses, no dot or space at the end.
     */
    fun clean(name: String): String {
        val n = name.trim().filter { it >= ' ' && it !in FORBIDDEN }.trimEnd('.', ' ')
        return if (n == "." || n == "..") "" else n
    }

    private const val FORBIDDEN = "/\\:*?\"<>|"

    /** A path inside the torrent: each part cleaned, none empty, nothing that climbs out. */
    fun safePath(path: String): String? {
        val parts = path.trim().split('/').map { clean(it) }
        if (parts.isEmpty() || parts.any { it.isEmpty() }) return null
        return parts.joinToString("/")
    }

    /** Renames that give [folder] (a path in the torrent) the name [newName] (LB-16). */
    fun folder(paths: Map<Int, String>, folder: String, newName: String): Map<Int, String> {
        val n = clean(newName)
        if (n.isEmpty() || folder.isEmpty()) return emptyMap()
        val parent = folder.substringBeforeLast('/', "")
        val target = if (parent.isEmpty()) n else "$parent/$n"
        if (target == folder) return emptyMap()
        return paths.filterValues { it.startsWith("$folder/") }.mapValues { (_, p) -> target + p.removePrefix(folder) }
    }

    data class Change(val index: Int, val before: String, val after: String)

    /** A batch rename plan (LB-23): its changes and why it cannot be applied, if it cannot. */
    data class Plan(val changes: List<Change>, val problem: String?)

    /**
     * Replaces [find] by [replace] in the file NAMES (never the folders), as text or as a regular
     * expression, then numbers them when [numbering] holds « # » (# → 1, 2… padded to the count).
     * With [find], only the names it matches change (and are numbered); without it, numbering
     * applies to every file. Refused: an invalid expression, an empty name, two files given the
     * same path, and a file given the present path of another one (libtorrent renames one file at
     * a time, so the other would still be in the way).
     */
    @Suppress("CyclomaticComplexMethod", "ReturnCount") // each refusal returns its own reason
    fun batch(paths: Map<Int, String>, find: String, replace: String, regex: Boolean, numbering: String = ""): Plan {
        val pattern = if (regex) runCatching { Regex(find) }.getOrElse { return Plan(emptyList(), "Expression invalide : ${it.message}") } else null
        val sorted = paths.entries.sortedBy { it.key }
        val width = sorted.size.toString().length
        val changes = ArrayList<Change>()
        var n = 0
        for ((i, p) in sorted) {
            val dir = p.substringBeforeLast('/', "")
            val name = p.substringAfterLast('/')
            val matches = find.isEmpty() || (pattern?.containsMatchIn(name) ?: name.contains(find))
            if (!matches) continue
            var after = when {
                find.isEmpty() -> name
                pattern != null -> runCatching { pattern.replace(name, replace) }.getOrElse { return Plan(emptyList(), "Remplacement invalide : ${it.message}") }
                else -> name.replace(find, replace)
            }
            if (numbering.contains('#')) {
                val ext = after.substringAfterLast('.', "")
                n++
                after = numbering.replace("#", n.toString().padStart(width, '0')) + if (ext.isNotEmpty() && '.' in after) ".$ext" else ""
            }
            after = clean(after)
            if (after.isEmpty()) return Plan(emptyList(), Texts.get("bt.btFileTree.nomDeviendraitVide", name))
            val full = if (dir.isEmpty()) after else "$dir/$after"
            if (full != p) changes += Change(i, p, full)
        }
        val finals = paths.toMutableMap().apply { changes.forEach { put(it.index, it.after) } }
        val twice = finals.values.groupingBy { it.lowercase() }.eachCount().filterValues { it > 1 }.keys
        if (twice.isNotEmpty()) return Plan(changes, Texts.get("bt.btFileTree.deuxFichiersAuraient", twice.first()))
        val present = paths.entries.associate { it.value.lowercase() to it.key }
        val blocked = changes.firstOrNull { c -> present[c.after.lowercase()]?.let { it != c.index } == true }
        if (blocked != null) return Plan(changes, "« ${blocked.after.substringAfterLast('/')} » est déjà le nom d'un autre fichier : renomme en deux fois")
        return Plan(changes, null)
    }
}
