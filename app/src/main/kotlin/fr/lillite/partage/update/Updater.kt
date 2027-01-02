package fr.lillite.partage.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import fr.lillite.partage.BuildConfig
import fr.lillite.partage.MainActivity
import fr.lillite.partage.PartageApp
import fr.lillite.partage.R
import fr.lillite.partage.core.Due
import fr.lillite.partage.core.Journal
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

/**
 * The packages downloaded by an earlier run of the app: installed since, or to be downloaded and
 * checked again anyway (nothing is remembered of the check). Each weighs tens of megabytes, which
 * an almost full phone needs.
 */
internal fun deleteOldPackages(cacheDir: File) {
    cacheDir.listFiles { d -> d.isDirectory && (d.name == "mise-a-jour" || d.name.startsWith("extension-")) }.orEmpty()
        .flatMap { it.listFiles().orEmpty().toList() }
        .forEach { if (it.delete()) Journal.i("Mises à jour", "Fichier d'installation déjà utilisé effacé : ${it.name}") }
}

/**
 * Built-in update (lot N): reads the project's public releases on GitHub, picks the newest one
 * the user accepts (test versions included or not), downloads the APK of the phone's processor,
 * checks its SHA-256 against the one GitHub publishes and its signing key against the installed
 * app's, then installs it with Android's PackageInstaller. On Android 12 and later, once this
 * app installed itself, Android lets it update without asking again. Nothing about the user is
 * sent: one public request to GitHub. Off in builds made with -PsansMiseAJour (F-Droid).
 */
class Updater(private val app: PartageApp) {
    @Serializable
    data class Asset(val name: String, val size: Long = 0, val digest: String? = null, @SerialName("browser_download_url") val url: String)

    @Serializable
    data class Release(
        @SerialName("tag_name") val tag: String,
        val name: String? = null,
        val body: String? = null,
        val prerelease: Boolean = false,
        val draft: Boolean = false,
        @SerialName("published_at") val published: String? = null,
        val assets: List<Asset> = emptyList(),
    ) {
        /** versionCode of the APKs of this release: 1000 + the CI build number in the tag (see app/build.gradle.kts). */
        val versionCode: Long? get() = UpdatePolicy.versionCode(tag)
    }

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class UpToDate(val current: String) : State
        data class Available(val release: Release, val asset: Asset, val fixes: List<Int>) : State
        data class Downloading(val release: Release, val done: Long, val total: Long) : State

        /** [checked] false: GitHub publishes no SHA-256 for this file; only the user can then ask to install it. */
        data class Ready(val release: Release, val file: File, val checked: Boolean = true) : State
        data object Installing : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val prefs get() = app.getSharedPreferences("mises-a-jour", Context.MODE_PRIVATE)
    private val dir get() = File(app.cacheDir, "mise-a-jour").apply { mkdirs() }

    val enabled: Boolean get() = BuildConfig.MISE_A_JOUR

    /** At the start of the app, before any download of this run. */
    suspend fun deleteOldPackages() = busy.withLock { if (verified == null) deleteOldPackages(app.cacheDir) }

    @Suppress("DEPRECATION")
    private fun installed(): PackageInfo = app.packageManager.getPackageInfo(
        app.packageName,
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES,
    )

    @Suppress("DEPRECATION")
    private fun versionCode(p: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

    /** The APK for this phone: its first supported ABI, else the universal one. */
    fun pickAsset(r: Release): Asset? = chooseApk(r, Build.SUPPORTED_ABIS.toList())

    /** Looks for a newer version. [auto]: the daily check, which says nothing when there is none. */
    suspend fun check(auto: Boolean = false): State = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext State.Idle.also { _state.value = it }
        if (!auto) _state.value = State.Checking
        val result = runCatching {
            val releases = releases()
            val mine = installed()
            val (wanted, stable) = accepted()
            val best = UpdatePolicy.newest(releases, stable, wanted)
            prefs.edit { putLong("derniereVerification", System.currentTimeMillis()) }
            val asset = best?.let(::pickAsset)
            if (best == null || asset == null || best.versionCode!! <= versionCode(mine)) State.UpToDate(mine.versionName ?: "?")
            else {
                val fixes = runCatching { fr.lillite.partage.diag.BugReport(app).fixedIn(UpdatePolicy.brought(releases, best, versionCode(mine)).joinToString("\n") { it.body.orEmpty() }) }.getOrDefault(emptyList())
                Journal.i("Mises à jour", "Nouvelle version ${best.tag} disponible (installée : ${mine.versionName})")
                State.Available(best, asset, fixes)
            }
        }.getOrElse { State.Failed(appText(R.string.uy_updater_verification_impossible, said(it, R.string.uy_updater_erreur_seule))) }
        if (!auto || result is State.Available) _state.value = result
        // Nothing newer for this user (installed, or test versions turned off): no more check on opening for it.
        if (result is State.UpToDate) prefs.edit { remove("annoncee") }
        if (auto && result is State.Available && prefs.getString("annoncee", null) != result.release.tag) {
            prefs.edit { putString("annoncee", result.release.tag) }
            // App on screen: its window already shows the new version, no notification on top of it.
            if (!onScreen()) notifyAvailable(result.release)
        }
        result
    }

    // ---- The window that opens by itself in the app when a new version is out ----

    /** True when the window may offer [tag]: the user did not choose « Ignorer cette version » for it. */
    fun offered(tag: String): Boolean = prefs.getString("versionIgnoree", null) != tag

    /** « Ignorer cette version »: the window stays closed for [tag]; the next version opens it again. */
    fun ignore(tag: String) = prefs.edit { putString("versionIgnoree", tag) }

    /**
     * On opening the app: the daily check when it is due, or again when a version was already
     * announced (the app may have been closed since; its window needs the release to show it).
     * Never more than the daily request otherwise.
     */
    suspend fun checkOnOpen() {
        // Its preferences file is read off the main thread (PF-C15, StrictMode at each opening).
        val ask = withContext(Dispatchers.IO) { askOnOpen() }
        if (ask) check(auto = true)
    }

    private fun askOnOpen(): Boolean = UpdatePolicy.checkOnOpen(
        enabled = enabled, dailyCheck = app.prefs.settings.value.autoUpdateCheck, idle = _state.value is State.Idle,
        due = due(),
        announced = prefs.getString("annoncee", null).let { UpdatePolicy.announcedNewer(it, versionCode(installed())) && it != null && offered(it) },
    )

    /** One download or installation at a time: a second touch on the button waits, then finds it done. */
    private val busy = Mutex()

    /** The last APK downloaded and checked: « Réessayer » after a refused installation does not download it again. */
    @Volatile private var verified: State.Ready? = null

    /** True when the app is on screen (its activity in front). */
    private fun onScreen(): Boolean = runCatching {
        android.app.ActivityManager.RunningAppProcessInfo().also { android.app.ActivityManager.getMyMemoryState(it) }.importance ==
            android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }.getOrDefault(false)

    /**
     * « Télécharger et installer » (also « Réessayer »): downloads and checks the APK, unless the
     * same version is already downloaded and checked, then installs it when Android allows it.
     */
    suspend fun downloadAndInstall(r: Release, a: Asset) {
        if (!busy.tryLock()) return
        try {
            // downloaded before its SHA-256 was published: again, to compare it now
            val again = verified?.takeIf { it.release.tag == r.tag && it.file.isFile && (it.checked || UpdatePolicy.sha256(a.digest) == null) }
            val ready = again ?: fetchChecked(r, a)
            if (ready is State.Ready) _state.value = ready
            if (UpdatePolicy.installNow(ready, canInstall())) withContext(Dispatchers.IO) { install((ready as State.Ready).file) }
        } finally {
            busy.unlock()
        }
    }

    /** True when the daily check is due. */
    fun due(): Boolean = enabled && app.prefs.settings.value.autoUpdateCheck &&
        Due.passed(prefs.getLong("derniereVerification", 0), 24 * 3600_000L)

    /** Downloads and checks the APK: its SHA-256 (published by GitHub) and its signing key (the installed app's). */
    suspend fun download(r: Release, a: Asset): State = busy.withLock { fetchChecked(r, a) }

    private suspend fun fetchChecked(r: Release, a: Asset): State = withContext(Dispatchers.IO) {
        _state.value = State.Downloading(r, 0, a.size)
        verified = null
        val result = runCatching {
            dir.listFiles()?.forEach { it.delete() }
            val file = File(dir, a.name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
            val expected = fetch(a, file) { done, total -> _state.value = State.Downloading(r, done, total) }
            checkSignature(file)
            if (expected == null) Journal.w("Mises à jour", "${r.tag} : empreinte non publiée, installation seulement si l'utilisateur la demande (même clé de signature)")
            else Journal.i("Mises à jour", "${r.tag} téléchargée et vérifiée (empreinte identique, même clé de signature)")
            State.Ready(r, file, checked = expected != null).also { verified = it }
        }.getOrElse { State.Failed(said(it, R.string.uy_updater_telechargement_impossible)) }
        _state.value = result
        result
    }

    @Suppress("DEPRECATION")
    private fun checkSignature(file: File) {
        val pm = app.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val apk = pm.getPackageArchiveInfo(file.path, flags) ?: run { file.delete(); error(appText(R.string.uy_updater_fichier_appli_android)) }
        check(apk.packageName == app.packageName) { file.delete(); appText(R.string.uy_updater_fichier_autre_appli) }
        check(versionCode(apk) > versionCode(installed())) { file.delete(); appText(R.string.uy_updater_fichier_plus_recent) }
        val theirs = signers(apk)
        val mine = signers(installed())
        check(theirs.isNotEmpty() && theirs == mine) {
            file.delete()
            appText(R.string.uy_updater_nouvelle_version_signee)
        }
    }

    @Suppress("DEPRECATION")
    private fun signers(p: PackageInfo): Set<String> {
        val certs = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }?.toList()
        else p.signatures?.toList()
        return certs.orEmpty().map { c -> MessageDigest.getInstance("SHA-256").digest(c.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    /** Whether Android lets this app install packages (« Installer des applis inconnues »). */
    fun canInstall(): Boolean = app.packageManager.canRequestPackageInstalls()

    /** Installs the checked APK with PackageInstaller; Android asks the user unless it allows a silent update. */
    fun install(file: File) {
        _state.value = State.Installing
        runCatching { installPackage(file, app.packageName, extension = null) }
            .onFailure { _state.value = State.Failed(appText(R.string.uy_updater_installation_impossible_detail, said(it, R.string.uy_updater_erreur_seule, installing = true))) }
    }

    private fun installPackage(file: File, packageName: String, extension: Extension?) {
        run {
            val installer = app.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(packageName)
                setSize(file.length())
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                if (Build.VERSION.SDK_INT >= 33) setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { s ->
                s.openWrite("partage.apk", 0, file.length()).use { out -> file.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val pi = PendingIntent.getBroadcast(app, extension?.requestCode ?: 7400,
                    Intent(app, InstallResult::class.java).setPackage(app.packageName)
                        .putExtra(EXTRA_EXTENSION, extension != null).putExtra(EXTRA_WHICH, extension?.name), flags)
                Journal.i("Mises à jour", "Installation de ${file.name} demandée à Android")
                s.commit(pi.intentSender)
            }
        }
    }

    /** The reason for the screen, in the app's language; the exact one goes to the journal. */
    private fun said(e: Throwable, otherwise: Int, installing: Boolean = false): String {
        Journal.w("Mises à jour", "Arrêtée : ${e.message}", e)
        return updateWords(e, otherwise, installing)
    }

    /** The project's latest releases, newest first. */
    private fun releases(): List<Release> = json.decodeFromString(checkNotNull(github("releases?per_page=20")) { appText(R.string.uy_updater_github_repondu_http, 404) })

    /** The release GitHub marks as the latest stable one; null while the project has only test versions (404). */
    private fun latestStable(): Release? = github("releases/latest")?.let { json.decodeFromString(it) }

    /** Whether the user gets the test versions, and the latest stable release when it had to be asked for (RL-35, RL-36). */
    private fun accepted(): Pair<Boolean, Release?> {
        val s = app.prefs.settings.value
        if (s.preReleases) return true to null
        val stable = latestStable()
        if (!s.testVersionsUntilStable) return false to stable
        val waits = UpdatePolicy.waitsForStable(stable)
        // A stable version exists: stable versions only from now on, as the switch then shows.
        if (!waits) app.prefs.update { it.copy(testVersionsUntilStable = false) }
        return waits to stable
    }

    /** A public page of the project on GitHub's API; null when it does not exist. */
    private fun github(path: String): String? {
        val req = Request.Builder().url("https://api.github.com/repos/${BuildConfig.DEPOT}/$path")
            .header("Accept", "application/vnd.github+json").header("User-Agent", "PartageP2P").build()
        return fr.lillite.partage.search.Http.client.newCall(req).execute().use { r ->
            if (r.code == 404) return null
            check(r.isSuccessful) { appText(R.string.uy_updater_github_repondu_http, r.code) }
            r.body.string()
        }
    }

    /** Downloads [a] into [file] and checks its SHA-256 against GitHub's; returns the expected one (null: not published). */
    private fun fetch(a: Asset, file: File, onProgress: (Long, Long) -> Unit): String? {
        val req = Request.Builder().url(a.url).header("User-Agent", "PartageP2P").build()
        val md = MessageDigest.getInstance("SHA-256")
        // Big file and redirects to GitHub's storage: a client without the short call timeout of searches.
        val client = fr.lillite.partage.search.Http.client.newBuilder().callTimeout(java.time.Duration.ofMinutes(30)).followSslRedirects(true).build()
        client.newCall(req).execute().use { resp ->
            check(resp.isSuccessful) { appText(R.string.uy_updater_telechargement_refuse_http, resp.code) }
            val total = resp.body.contentLength().takeIf { it > 0 } ?: a.size
            resp.body.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var done = 0L; var last = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n); done += n
                        if (done - last > 512 * 1024) { last = done; onProgress(done, total) }
                    }
                }
            }
        }
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        val expected = UpdatePolicy.sha256(a.digest)
        check(expected == null || expected == sha) { file.delete(); appText(R.string.uy_updater_fichier_telecharge_correspond) }
        return expected
    }

    // ---- Extensions (separate apps: RAR with UnRAR, Python with Chaquopy): found in the same releases, checked the same way ----

    /** The extensions published next to the app: the start of their APK's name in the releases (build.yml), their package. */
    enum class Extension(val prefix: String, val packageName: String, val label: String, val requestCode: Int) {
        RAR("ExtensionRAR-", fr.lillite.partage.rar.contrat.RarContract.PACKAGE, "RAR", 7402),
        PYTHON("ExtensionPython-", fr.lillite.partage.python.contrat.PythonContract.PACKAGE, "Python", 7403),
    }

    sealed interface ExtensionState {
        data object Idle : ExtensionState
        data object Searching : ExtensionState
        data class Downloading(val done: Long, val total: Long) : ExtensionState

        /** Downloaded and signed by this app's key, but without a published SHA-256: waits for the user ([installUnchecked]). */
        data class Unchecked(val file: File) : ExtensionState
        data object Installing : ExtensionState
        data object Installed : ExtensionState
        data class Failed(val message: String) : ExtensionState
    }

    private val states = Extension.entries.associateWith { MutableStateFlow<ExtensionState>(ExtensionState.Idle) }

    /** The RAR extension's installation (kept under this name for the screens that show it). */
    val extension: StateFlow<ExtensionState> = states.getValue(Extension.RAR).asStateFlow()

    /** LD-39: the Python extension's installation. */
    val pythonExtension: StateFlow<ExtensionState> = states.getValue(Extension.PYTHON).asStateFlow()

    fun extensionState(which: Extension): StateFlow<ExtensionState> = states.getValue(which).asStateFlow()

    /**
     * Finds the newest extension [which] in the releases (test versions included: it is published
     * with each build), downloads it, checks its SHA-256 and that it is signed by this app's own key,
     * and asks Android to install it. Works in builds without the built-in update too: the user asked.
     */
    suspend fun installExtension(which: Extension = Extension.RAR): ExtensionState = withContext(Dispatchers.IO) {
        val state = states.getValue(which)
        state.value = ExtensionState.Searching
        val result = runCatching {
            val (wanted, stable) = accepted()
            val present = runCatching { app.packageManager.getPackageInfo(which.packageName, 0).longVersionCode }.getOrDefault(0L)
            val found = UpdatePolicy.forExtension(releases(), stable, wanted, present)
                .firstNotNullOfOrNull { r -> r.assets.firstOrNull { it.name.startsWith(which.prefix) && it.name.endsWith(".apk") }?.let { r to it } }
                ?: error(appText(R.string.uy_updater_extension_encore_publiee, which.label))
            val (r, a) = found
            val folder = File(app.cacheDir, "extension-" + which.name.lowercase()).apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val file = File(folder, a.name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
            val expected = fetch(a, file) { done, total -> state.value = ExtensionState.Downloading(done, total) }
            checkExtension(file, which)
            if (expected == null) {
                Journal.w("Mises à jour", "Extension ${which.label} ${r.tag} : empreinte non publiée, installation seulement si l'utilisateur la demande")
                return@runCatching ExtensionState.Unchecked(file)
            }
            Journal.i("Mises à jour", "Extension ${which.label} ${r.tag} téléchargée et vérifiée (empreinte identique, même clé de signature que l'appli)")
            state.value = ExtensionState.Installing
            installPackage(file, which.packageName, which)
            ExtensionState.Installing
        }.getOrElse { ExtensionState.Failed(said(it, R.string.uy_updater_installation_impossible, installing = state.value is ExtensionState.Installing)) }
        state.value = result
        result
    }

    /** « Installer quand même », after the warning of [ExtensionState.Unchecked]. */
    suspend fun installUnchecked(which: Extension) = withContext(Dispatchers.IO) {
        val state = states.getValue(which)
        val file = (state.value as? ExtensionState.Unchecked)?.file ?: return@withContext
        state.value = ExtensionState.Installing
        runCatching {
            checkExtension(file, which) // again: it waited in the cache
            installPackage(file, which.packageName, which)
        }.onFailure { state.value = ExtensionState.Failed(said(it, R.string.uy_updater_installation_impossible, installing = true)) }
    }

    @Suppress("DEPRECATION")
    private fun checkExtension(file: File, which: Extension) {
        val pm = app.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val apk = pm.getPackageArchiveInfo(file.path, flags) ?: run { file.delete(); error(appText(R.string.uy_updater_fichier_appli_android)) }
        check(apk.packageName == which.packageName) { file.delete(); appText(R.string.uy_updater_fichier_extension_refuse, which.label) }
        val theirs = signers(apk)
        check(theirs.isNotEmpty() && theirs == signers(installed())) {
            file.delete()
            appText(R.string.uy_updater_cette_extension_signee)
        }
    }

    internal fun extensionResult(ok: Boolean, message: String?, which: Extension = Extension.RAR) {
        states.getValue(which).value = if (ok) ExtensionState.Installed else ExtensionState.Failed(appText(R.string.uy_updater_android_refuse_installation, message ?: appText(R.string.uy_updater_erreur_seule)))
    }

    fun resetExtension(which: Extension = Extension.RAR) { states.getValue(which).value = ExtensionState.Idle }

    fun reset() { _state.value = State.Idle }

    internal fun failed(msg: String) { _state.value = State.Failed(msg) }

    private fun notifyAvailable(r: Release) = runCatching {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("mises-a-jour", appText(R.string.uy_updater_mises_jour_appli), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(app, 7401, Intent(app, MainActivity::class.java).putExtra(EXTRA_UPDATE, true)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(7401, NotificationCompat.Builder(app, "mises-a-jour").setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(appText(R.string.uy_updater_nouvelle_version_partage)).setContentText(appText(R.string.uy_updater_touche_voir_nouveautes, r.name ?: r.tag))
            .setContentIntent(open).setAutoCancel(true).build())
    }

    companion object {
        /**
         * The APK for [abis], best first, else the universal one. The extensions (RAR, Python) are
         * other apps, published next to ours: never taken for an update of this one. PF-A15: the
         * published APK is the optimized one; the debug one, published too (« -debug.apk »), is
         * never taken by the update.
         */
        internal fun chooseApk(r: Release, abis: List<String>): Asset? {
            val apks = r.assets.filter { a -> a.name.endsWith(".apk") && Extension.entries.none { a.name.startsWith(it.prefix) } }
            return abis.firstNotNullOfOrNull { abi -> apks.firstOrNull { it.name.endsWith("-$abi.apk") } }
                ?: apks.firstOrNull { it.name.endsWith("-universal.apk") }
        }

        const val EXTRA_UPDATE = "mise-a-jour"
        const val EXTRA_EXTENSION = "extension-rar"
        /** Which extension a PackageInstaller result is about ([Extension] name; absent: RAR, as before). */
        const val EXTRA_WHICH = "extension"
        const val EXTENSION_PACKAGE = fr.lillite.partage.rar.contrat.RarContract.PACKAGE
        /** Name of the RAR extension's APK in the releases (build.yml). */
        const val EXTENSION_PREFIX = "ExtensionRAR-"
        private val json = Json { ignoreUnknownKeys = true }
    }
}

/** Result of a PackageInstaller session: asks the user when Android requires it, notes the outcome. */
class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val app = context.applicationContext as PartageApp
        if (app.rescue) return
        val extension = intent.getBooleanExtra(Updater.EXTRA_EXTENSION, false)
        val which = intent.getStringExtra(Updater.EXTRA_WHICH)?.let { n -> Updater.Extension.entries.firstOrNull { it.name == n } } ?: Updater.Extension.RAR
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                Journal.i("Mises à jour", if (extension) "Extension ${which.label} installée" else "Nouvelle version installée")
                if (extension) app.updater.extensionResult(true, null, which)
            }
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: appText(R.string.uy_updater_erreur, status)
                Journal.w("Mises à jour", "Installation refusée : $msg")
                val shown = installerWords(status, msg)
                if (extension) app.updater.extensionResult(false, shown, which) else app.updater.failed(appText(R.string.uy_updater_android_refuse_installation, shown))
            }
        }
    }
}
