package fr.lillite.partage

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.security.heldWhileLocked
import fr.lillite.partage.ui.AddTorrentScreen
import fr.lillite.partage.ui.EmuleScreen
import fr.lillite.partage.ui.SearchScreen
import fr.lillite.partage.ui.SettingsScreen
import fr.lillite.partage.ui.TorrentsScreen

// FragmentActivity (a ComponentActivity): the app lock's fingerprint and code window needs it (CF-78).
class MainActivity : androidx.fragment.app.FragmentActivity() {
    private val vm: MainViewModel by viewModels()
    private val feedModel: FeedModel by viewModels()

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        result.forEach { (p, ok) -> fr.lillite.partage.core.Journal.i("Permissions", "${p.substringAfterLast('.')} : " + if (ok) "accordée" else "refusée") }
        if (result[LocalNetwork.PERMISSION] == true) vm.onLocalNetworkGranted()
        vm.refreshLocalNetwork()
        vm.refreshFolders()
    }

    private var clipboardAsked = false

    companion object {
        /** Set by the « Ajouter le lien copié » tile (CF-73). */
        const val EXTRA_CLIPBOARD = "presse-papiers"

        /** OA-93: the place shown and the history, kept while Android closes the app. */
        private const val HISTORY = "historique-pages"
    }

    /**
     * Opening the app starts the networks (Réglages › Appli › « Démarrer les réseaux à
     * l'ouverture »). Before, nothing started them until a search or a download, and the Home
     * screen showed « démarrage en cours… » meanwhile. The first-launch assistant keeps its own
     * button; a foreground service may be started here because the activity is visible.
     */
    override fun onStart() {
        super.onStart()
        vm.startOnOpen()
        // CF-78: back after the chosen delay, the lock is asked again
        vm.settings.value.let { s -> fr.lillite.partage.security.LockState.onStart(fr.lillite.partage.core.security.LockMode.of(s.appLock), s.appLockDelayS) }
    }

    override fun onStop() {
        super.onStop()
        // A rotation is not « away »: the lock is not asked again for it.
        if (!isChangingConfigurations) fr.lillite.partage.security.LockState.onStop()
        // PF-D6: a setting just changed is on disk before the app leaves the screen (Android may end it).
        (application as PartageApp).prefs.flush(maxMs = 1_000)
    }

    // CF-62: the screens in the language chosen for the app (Android before 13 does not do it itself).
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(fr.lillite.partage.i18n.AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        fr.lillite.partage.i18n.AppLanguage.applyToEngines(this)
        fr.lillite.partage.diag.AppWatch.activityCreated()
        super.onCreate(savedInstanceState)
        if (Rescue.active(this)) {
            // PN-21: finished here, this activity never reaches onStart nor the view model
            startActivity(Intent(this, RescueActivity::class.java))
            finish()
            return
        }
        fr.lillite.partage.diag.Sections.trace(fr.lillite.partage.diag.Sections.ACTIVITE) { create(savedInstanceState) }
    }

    /** The screen itself, measured as one step of the start (cahier PF-H4). */
    private fun create(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        // OA-93: the history first, so that a notification that reopens the app leaves the page shown before
        savedStateRegistry.consumeRestoredStateForKey(HISTORY)?.getStringArrayList(HISTORY)?.let(vm.nav::restore)
        savedStateRegistry.registerSavedStateProvider(HISTORY) { Bundle().apply { putStringArrayList(HISTORY, ArrayList(vm.nav.save())) } }
        // After a rotation or a theme change: no second permission prompt, and the same link is not handled twice.
        if (savedInstanceState == null) {
            // AL-2: at first launch, the assistant explains them first; they are asked when it closes
            if (vm.settings.value.onboardingDone) LaunchPermissions.ask(this, permissions, vm.permissionsAnswered)
            handle(intent)
        }
        setContent {
            val prefs by vm.settings.collectAsState()
            val ask by vm.askPermissions.collectAsState()
            androidx.compose.runtime.LaunchedEffect(ask) {
                if (ask) {
                    vm.askPermissions.value = false
                    LaunchPermissions.ask(this@MainActivity, permissions, vm.permissionsAnswered)
                }
            }
            // CF-79: screenshots and the recent apps' preview, as chosen
            androidx.compose.runtime.LaunchedEffect(prefs.secureScreen) { fr.lillite.partage.security.applySecureScreen(this@MainActivity, prefs.secureScreen) }
            val lockMode = fr.lillite.partage.core.security.LockMode.of(prefs.appLock)
            androidx.compose.runtime.LaunchedEffect(lockMode) { if (lockMode == fr.lillite.partage.core.security.LockMode.OFF) fr.lillite.partage.security.LockState.turnedOff() }
            Theme(prefs.theme, prefs.dynamicColor, prefs.display) {
                androidx.compose.runtime.CompositionLocalProvider(fr.lillite.partage.security.LocalLockMode provides lockMode) {
                    // CF-78: the whole app behind the lock (mode « À l'ouverture »)
                    fr.lillite.partage.security.LockGate(messages = false) { Root(vm) }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refreshLocalNetwork() // the user may have changed it in the system settings
        vm.refreshFolders() // all files access may just have been granted
        window.decorView.post { fr.lillite.partage.diag.AppWatch.firstFrame() }
    }

    /** Android lets an app read the clipboard only while it has the focus: checked each time it comes back (CF-31). */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val cm = getSystemService(android.content.ClipboardManager::class.java) ?: return
        val text = runCatching { cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this) }.getOrNull()
        vm.checkClipboard(text, clipboardAsked)
        clipboardAsked = false
    }

    /** Asked again from the Networks screen after a refusal. */
    fun askLocalNetwork() = permissions.launch(arrayOf(LocalNetwork.PERMISSION))

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    /** magnet:, ed2k: links and .torrent files opened from other apps. */
    private fun handle(intent: Intent?) {
        intent?.getLongExtra(SavedSearches.EXTRA_SAVED, 0L)?.takeIf { it != 0L }?.let { vm.openSaved(it); return }
        // A message notification: its conversation opens, not the home screen.
        intent?.getStringExtra(MessageActions.EXTRA_CHAT)?.let { vm.openChat(it); return }
        // An alert of the Flux (FX-3): its matches open in the Flux.
        intent?.getLongExtra(FeedAlerts.EXTRA_ALERT, 0L)?.takeIf { it != 0L }?.let { feedModel.openAlert(it); vm.goTo(Tabs.FEED); return }
        // « Ouvrir » on a download's notification: its network's tab (CF-32).
        intent?.getStringExtra(TransferNotifications.EXTRA_TAB)?.let { vm.goTo(it); return }
        // AF-25: « Affichage par défaut » from the icon, when a display setting made the app hard to read.
        if (intent?.getBooleanExtra(Shortcuts.EXTRA_DEFAULT_DISPLAY, false) == true) {
            // at once from the icon; the same request from elsewhere is confirmed first
            if (Shortcuts.takeDisplayAsked()) vm.defaultDisplay() else vm.askDefaultDisplay()
            return
        }
        // OA-36: « Rechercher partout » from a long press on the app icon
        if (intent?.getBooleanExtra(Shortcuts.EXTRA_FIND, false) == true) {
            vm.openFind()
            return
        }
        // « Créer un torrent » from a long press on the app icon (CT-5).
        if (intent?.getBooleanExtra(Shortcuts.EXTRA_CREATE, false) == true) { vm.goTo(Tabs.TORRENTS); vm.openCreateTorrent(); return }
        // The « Ajouter le lien copié » tile (CF-73): the clipboard is read when the window gets the focus.
        if (intent?.getBooleanExtra(EXTRA_CLIPBOARD, false) == true) { clipboardAsked = true; return }
        if (intent?.getBooleanExtra(fr.lillite.partage.update.Updater.EXTRA_UPDATE, false) == true) { vm.updateLater(); vm.openSettings("update"); return }
        if (intent?.getBooleanExtra(fr.lillite.partage.automation.BackupNotices.EXTRA_BACKUP, false) == true) { vm.openSettings("fullbackup"); return }
        if (intent?.getBooleanExtra(fr.lillite.partage.files.FolderNotices.EXTRA_FOLDERS, false) == true) { vm.openSettings("app"); return }
        if (intent?.getBooleanExtra(fr.lillite.partage.files.FilePipeline.EXTRA_LIBRARY, false) == true) { vm.openHomePage("fichiers"); return }
        if (intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE) { shared(intent); return }
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        // Never start a transfer on another app's behalf: always ask first.
        when (uri.scheme) {
            // Lot A: another device's QR code. The page shows it and nothing happens before a confirmation.
            "partagep2p" -> when (uri.host) {
                "passage" -> { fr.lillite.partage.automation.Handovers.pendingLink.value = uri.toString(); vm.openSettings("passage") }
                "piloter" -> { fr.lillite.partage.automation.Handovers.pendingRemote.value = uri.toString(); vm.openSettings("remote") }
            }
            // The add screen is itself the confirmation: nothing starts until "Ajouter".
            "magnet" -> vm.openAddLink(uri.toString(), originDetail = appText(R.string.up_mainactivity_ouvert_depuis_autre))
            "ed2k" -> {
                val label = fr.lillite.partage.core.Links.parse(uri.toString()).let {
                    when (it) {
                        is fr.lillite.partage.core.ParsedLink.Magnet -> it.name ?: appText(R.string.up_mainactivity_lien_magnet)
                        is fr.lillite.partage.core.ParsedLink.Ed2kFile -> it.name
                        is fr.lillite.partage.core.ParsedLink.Ed2kServer -> appText(R.string.up_socle_serveur, it.host, it.port)
                        is fr.lillite.partage.core.ParsedLink.Ed2kServerList -> appText(R.string.up_mainactivity_liste_serveurs)
                        is fr.lillite.partage.core.ParsedLink.Ed2kNodesList -> appText(R.string.up_mainactivity_contacts_kad_nodes)
                        // a friend's QR code read by the phone's camera (CF-24)
                        is fr.lillite.partage.core.ParsedLink.Ed2kFriend -> appText(R.string.up_mainactivity_ajouter_ami, it.name, it.host, it.port)
                        else -> null
                    }
                } ?: return
                vm.propose(MainViewModel.Pending.Link(uri.toString(), label))
            }
            // A cloud provider (Drive…) downloads the file while it is read: never on the main thread.
            "content" -> vm.openAddUri(uri)
        }
    }

    /** Files or text shared from another app (CF-26): files go to a friend, links to the add screen. */
    @Suppress("DEPRECATION")
    private fun shared(intent: Intent) {
        val uris = buildList {
            if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
                intent.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM)?.let { addAll(it) }
            } else {
                intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)?.let { add(it) }
            }
        }
        // « Télécharger avec Partage P2P » in the share menu (CF-75): a .torrent or a collection is added, not sent to a friend.
        if (intent.component?.className?.endsWith(".TelechargerPartage") == true && uris.size == 1) {
            val u = uris.first()
            val name = runCatching {
                contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull().orEmpty().lowercase()
            when {
                name.endsWith(".emulecollection") -> { vm.openCollection(u); return }
                name.endsWith(".torrent") || intent.type == "application/x-bittorrent" -> { vm.openAddUri(u); return }
            }
        }
        if (uris.isNotEmpty()) { vm.proposeShare(uris); return }
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim() ?: return
        val link = Regex("(magnet:\\?\\S+|ed2k://\\S+)", RegexOption.IGNORE_CASE).find(text)?.value
        when {
            link == null -> vm.copyMessage(appText(R.string.up_mainactivity_aucun_lien_magnet))
            link.startsWith("magnet:", ignoreCase = true) -> vm.openAddLink(link)
            else -> vm.propose(MainViewModel.Pending.Link(link, fr.lillite.partage.core.Links.parse(link).let {
                (it as? fr.lillite.partage.core.ParsedLink.Ed2kFile)?.name ?: appText(R.string.up_mainactivity_lien)
            }))
        }
    }
}

/**
 * Light, dark or like the phone, and Material You, as before; plus Réglages › Apparence (cahier
 * AF: sizes, accent colour, AMOLED black, font, corners), which changes nothing at its defaults.
 */
@Composable
internal fun Theme(mode: String, dynamic: Boolean, display: DisplaySettings, content: @Composable () -> Unit) {
    fr.lillite.partage.ui.DisplayTheme(mode, dynamic, display, content)
}

@Composable
internal fun Root(vm: MainViewModel) {
    val prefs by vm.settings.collectAsState()
    // Saving or sharing a .torrent from any screen: picker, share sheet, private-torrent warning.
    fr.lillite.partage.ui.TorrentFilesHost(vm)
    // « Créer un torrent », opened from the Torrents tab, the home screen, the icon or the share menu.
    fr.lillite.partage.ui.CreateTorrentHost(vm)
    var tab by rememberSaveable { mutableStateOf(prefs.startTab.takeIf { it in Tabs.ALL } ?: Tabs.HOME) }
    // OA-13, OA-93: the places left by links, the last one first to go back to
    val trail by vm.nav.trail.collectAsState()
    val windowWidth = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
    val widthDp = with(androidx.compose.ui.platform.LocalDensity.current) { windowWidth.toDp().value.toInt() }
    val wide = Tabs.useRail(widthDp)
    // GE-4: on a very wide window the rail becomes a permanent drawer, same pages and same actions
    val drawer = Tabs.useDrawer(widthDp)

    // a page of the Accueil outside the bar; not when the wide-screen rail lists every page (OA-15)
    fun asideNow(id: String) = !(wide && prefs.railAll) && Tabs.isAside(id, prefs.tabOrder, prefs.barSize)

    val aside = asideNow(tab)
    val before = trail.lastOrNull()?.let(fr.lillite.partage.nav.Navigator::tabOf)
    // Back goes to the place the page was opened from (OA-13, OA-93); on a tab chosen in the bar, to
    // the opening tab before leaving the app (CF-57). null: the app is left.
    val back = before ?: Tabs.back(tab, before, prefs.startTab, aside, asideNow(prefs.startTab))
    fun goBack() {
        val place = vm.nav.trail.value.lastOrNull()
        if (place != null) vm.goBackTo(place) else tab = back ?: Tabs.HOME
    }
    BackHandler(enabled = back != null) { goBack() }
    val arrow = fr.lillite.partage.ui.rememberBackPress()
    val goTab by vm.goTab.collectAsState()

    // a page chosen in the bar or the rail: the way back to « Rechercher partout » is forgotten (OA-31)
    fun pick(next: String) {
        vm.findReturnUsed()
        tab = next
        vm.nav.pick(next)
    }

    // a page opened from another one remembers it, for « Retour » (OA-13)
    fun show(next: String) {
        vm.jumpTo(next)
        tab = next
    }

    // OA-90: back from a page to the tab it was opened from
    val backAsked by vm.goBack.collectAsState()
    LaunchedEffect(backAsked) {
        backAsked?.let {
            tab = it
            vm.goBackShown()
        }
    }

    LaunchedEffect(goTab) {
        goTab?.let {
            tab = it
            vm.tabShown()
        }
    }
    // JR-9: which screen the user is on, for the « last actions » of a report (never what they type).
    LaunchedEffect(tab) {
        vm.nav.shown(tab)
        // OA-31: another tab shown (bar, « Plus », a link, « Retour ») forgets the way back to the search
        vm.findPageChanged(tab)
        fr.lillite.partage.core.Journal.action("onglet " + Tabs.label(tab))
    }
    // PF-C11: the tab touched shows as chosen at the next frame, and its page is built at the frame
    // after. Built in the same frame, a heavy page held the bar's change back by a second or two.
    var page by remember { mutableStateOf(tab) }
    LaunchedEffect(tab) { if (page != tab) fr.lillite.partage.diag.Sections.tabChange { page = tab } }
    // OA-93: once the page of the link is built, it has read where it was opened from
    val arrival by vm.arrival.collectAsState()
    LaunchedEffect(page, arrival) {
        arrival?.takeIf { it.tab == page }?.let {
            repeat(2) { withFrameNanos { } }
            vm.arrivalSeen(it)
        }
    }
    val snackbar = remember { SnackbarHostState() }
    val message by vm.message.collectAsState()
    LaunchedEffect(message) {
        message?.let { text ->
            // EM-32: a message with « Annuler » stays 30 s
            val undo = vm.undo.value?.takeIf { it.first == text }?.second
            val undone = if (undo == null) { snackbar.showSnackbar(text); false } else kotlinx.coroutines.withTimeoutOrNull(30_000) {
                snackbar.showSnackbar(text, actionLabel = appText(R.string.up_mainactivity_annuler), duration = androidx.compose.material3.SnackbarDuration.Indefinite) ==
                    androidx.compose.material3.SnackbarResult.ActionPerformed
            } == true
            vm.messageShown()
            if (undone) undo?.invoke()
        }
    }
    val pending by vm.pending.collectAsState()
    val goSearch by vm.goSearch.collectAsState()
    LaunchedEffect(goSearch) {
        if (goSearch > 0) {
            show(Tabs.SEARCH)
            vm.goSearchShown()
        }
    }
    // The windows below (dialogs) wait until the app has started: see startupDone().
    val started = startupDone()
    // OA-31, OA-36: « Rechercher partout », from anywhere; « Retour » on a result's page comes back to it
    fr.lillite.partage.ui.FindHost(vm, started, ::show)
    // « Fully drawn » for Android and the CI's measures (timeToFullDisplay, cahier PF-B2): the first
    // screen is drawn and the main thread has gone idle, so the app answers at once.
    androidx.activity.compose.ReportDrawnWhen { started }
    if (started) heldWhileLocked(pending)?.let { p ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { vm.confirmPending(false) },
            title = { Text(appText(R.string.up_mainactivity_ajouter_telechargement)) },
            text = { Text(p.label) },
            confirmButton = { androidx.compose.material3.TextButton({ vm.confirmPending(true) }) { Text(appText(R.string.up_mainactivity_telecharger)) } },
            dismissButton = { androidx.compose.material3.TextButton({ vm.confirmPending(false) }) { Text(appText(R.string.up_mainactivity_annuler)) } },
        )
    }
    val addRequest by vm.addRequest.collectAsState()
    val verify by vm.verify.collectAsState()
    if (started) heldWhileLocked(verify)?.let { url ->
        // one page per site: the next one of a series starts afresh
        androidx.compose.runtime.key(url) { fr.lillite.partage.ui.SiteVerificationDialog(vm, url, vm::verificationDone, vm::closeVerification) }
    }
    // after the site's page: a magnet touched there opens above it, a rotation included (DG-77)
    if (started) heldWhileLocked(addRequest) { it.token }?.let { AddTorrentScreen(vm, it) }
    val siteSettings by vm.siteSettings.collectAsState()
    if (started) heldWhileLocked(siteSettings)?.let { id -> fr.lillite.partage.ui.SiteSettingsDialog(vm, id, vm::closeSiteSettings) }
    val openChat by vm.openChat.collectAsState()
    if (started) openChat?.let { key -> fr.lillite.partage.ui.MessagesScreen(vm, key) }
    val shareTo by vm.shareToFriend.collectAsState()
    if (started) heldWhileLocked(shareTo.ifEmpty { null })?.let { fr.lillite.partage.ui.ShareToFriendDialog(vm, it) }
    val shareAsk by vm.shareQuestions.ask.collectAsState()
    if (started) heldWhileLocked(shareAsk) { it.places }?.let { fr.lillite.partage.ui.SharePrivacyDialog(it, vm.shareQuestions::answer, vm.shareQuestions::cancel) }
    val displayAsked by vm.defaultDisplayAsked.collectAsState()
    if (started && heldWhileLocked(displayAsked.takeIf { it }) != null) fr.lillite.partage.ui.DefaultDisplayDialog(vm)
    val webLink by vm.webLink.collectAsState()
    if (started) heldWhileLocked(webLink)?.let { w ->
        val ctx = LocalContext.current
        androidx.compose.material3.AlertDialog(
            onDismissRequest = vm::closeWebLink,
            title = { Text(appText(R.string.up_mainactivity_ouvrir_lien)) },
            text = { Text(appText(R.string.up_mainactivity_site_reel) + w.host + "\n\n" + w.url) },
            confirmButton = {
                androidx.compose.material3.TextButton({
                    vm.closeWebLink()
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, w.url.toUri())) }
                }) { Text(appText(R.string.up_mainactivity_ouvrir)) }
            },
            dismissButton = { androidx.compose.material3.TextButton(vm::closeWebLink) { Text(appText(R.string.up_mainactivity_annuler)) } },
        )
    }
    val clip by vm.clipLink.collectAsState()
    if (started) heldWhileLocked(clip)?.let { link -> fr.lillite.partage.ui.ClipboardLinkDialog(vm, link, prefs.emule.addPresets) }
    val conversations by vm.conversations.collectAsState()
    val unread = conversations.sumOf { it.unread }
    val transfers by vm.transfers.collectAsState()
    // badges (CF-57): unread messages on eMule, transfers in error on their network
    val btErrors = transfers.count { it.network == fr.lillite.partage.core.NetworkId.BITTORRENT && it.state == fr.lillite.partage.core.TransferState.ERROR }
    val ed2kErrors = transfers.count { it.network == fr.lillite.partage.core.NetworkId.ED2K && it.state == fr.lillite.partage.core.TransferState.ERROR }
    if (!prefs.onboardingDone) {
        // Full screen in the app's own window (not a dialog), in place of the tabs until it is done.
        fr.lillite.partage.ui.OnboardingScreen(vm)
        return
    }
    if (started && heldWhileLocked(true) != null) {
        fr.lillite.partage.ui.WhatsNewDialog(vm, prefs.newsSeen)
        fr.lillite.partage.ui.CrashOfferDialog(vm)
        fr.lillite.partage.ui.ExternalStopDialog(vm)
        // A new version: its window opens by itself, wherever the user is (Réglages › Mises à jour stays).
        val ctx = LocalContext.current
        val newsPending = remember(prefs.newsSeen) { WhatsNew.titles(ctx).any { it !in prefs.newsSeen } }
        // OA-76: the tour of the reorganisation, once, after « Quoi de neuf »; the update window waits for both
        val touring = !newsPending && fr.lillite.partage.nav.AppTour.ID !in prefs.tourSeen
        fr.lillite.partage.ui.UpdateDialog(vm, blocked = newsPending || touring)
        if (touring) fr.lillite.partage.ui.AppTourDialog(vm)
    }
    // BB-1 to BB-7: five chosen pages + « Plus » at the bottom; a side rail with every page on a wide screen
    val feedModel: FeedModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val feedUnread by feedModel.unread.collectAsState()
    val feedSettings by feedModel.settings.collectAsState()
    val health by vm.health.collectAsState()
    fr.lillite.partage.ui.HealthWatch(vm)
    val badge: (String) -> Int = { id ->
        when (id) {
            Tabs.EMULE -> unread + ed2kErrors
            Tabs.TORRENTS -> btErrors
            Tabs.FEED -> if (feedSettings.badge) feedUnread else 0 // FX-25
            // OA-53: a red line in the Centre de santé marks Réglages
            Tabs.SETTINGS -> if (health?.light == fr.lillite.partage.health.HealthCenter.Light.RED) 1 else 0
            else -> 0
        }
    }
    var morePages by rememberSaveable { mutableStateOf(false) }
    var barDialog by rememberSaveable { mutableStateOf(false) }
    if (morePages) fr.lillite.partage.ui.MorePages(prefs.tabOrder, prefs.barSize, tab, badge, ::pick, { barDialog = true }) { morePages = false }
    if (barDialog) {
        fr.lillite.partage.ui.PageBarDialog(prefs.tabOrder, prefs.barSize, prefs.railAll, { l, n, r -> vm.update { it.copy(tabOrder = l, barSize = n, railAll = r) } }) { barDialog = false }
    }
    androidx.compose.foundation.layout.Row {
        if (drawer) {
            fr.lillite.partage.ui.PageDrawer(prefs.tabOrder, prefs.barSize, prefs.railAll, tab, badge, ::pick, { morePages = true }) { barDialog = true }
        } else if (wide) {
            fr.lillite.partage.ui.PageRail(prefs.tabOrder, prefs.barSize, prefs.railAll, tab, badge, ::pick, { morePages = true }) { barDialog = true }
        }
        Scaffold(
            modifier = Modifier.weight(1f),
            // next to the rail, the start inset is already taken by it
            contentWindowInsets = if (wide) {
                androidx.compose.material3.ScaffoldDefaults.contentWindowInsets.only(
                    androidx.compose.foundation.layout.WindowInsetsSides.End + androidx.compose.foundation.layout.WindowInsetsSides.Vertical,
                )
            } else androidx.compose.material3.ScaffoldDefaults.contentWindowInsets,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!wide) fr.lillite.partage.ui.PageBar(prefs.tabOrder, prefs.barSize, tab, badge, ::pick) { morePages = true }
            },
        ) { padding ->
            // OA-13: a page opened aside (outside the bar and « Plus ») has a Retour header above it
            val asideHeader = 56.dp
            val m = if (aside) Modifier.padding(padding).padding(top = asideHeader) else Modifier.padding(padding)
            if (aside) {
                androidx.compose.foundation.layout.Row(
                    Modifier.padding(padding).fillMaxWidth().height(asideHeader).testTag("page-a-part"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.IconButton(arrow, Modifier.testTag("retour-a-part")) {
                        androidx.compose.material3.Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            androidx.compose.ui.res.stringResource(R.string.oa_retour),
                        )
                    }
                    Text(fr.lillite.partage.ui.shownTabLabel(tab), style = MaterialTheme.typography.titleLarge)
                }
            }
            // each tab comes back as it was left: list position, sub-page, sub-tab (KeptPages)
            fr.lillite.partage.ui.KeptPages(page) { shown ->
                when (shown) {
                    Tabs.HOME -> fr.lillite.partage.ui.HomeScreen(vm, m, ::show)
                    Tabs.SEARCH -> SearchScreen(vm, m)
                    Tabs.TORRENTS -> fr.lillite.partage.ui.BitTorrentScreen(vm, m)
                    Tabs.EMULE -> EmuleScreen(vm, m)
                    Tabs.FEED -> fr.lillite.partage.ui.FeedScreen(vm, m)
                    Tabs.FILES -> androidx.compose.foundation.layout.Box(m) { fr.lillite.partage.ui.LibraryScreen(vm) }
                    Tabs.TRANSFERS -> androidx.compose.foundation.layout.Box(m) { fr.lillite.partage.ui.AllTransfersScreen(vm) }
                    else -> SettingsScreen(vm, m)
                }
            }
            // after the page: its « Retour » to the search is the one called (OA-31)
            fr.lillite.partage.ui.FindBack(vm, page)
        }
    }
}

/**
 * True once the app has started: its first screen is drawn and the main thread is idle.
 *
 * A Compose dialog window that receives a key (keyboard, remote, trackball) before its first
 * layout crashes Compose (« Cannot obtain node coordinator », Android 9, found by the monkey test).
 * While the app starts, the main thread is busy for a long time, so a dialog shown at once (a
 * magnet link that opened the app, « Nouveautés », a copied link…) stays in that state long enough
 * to be hit. Shown once the thread is idle, it is laid out within a frame. Recomputed after each
 * recreation (rotation…), which rebuilds the dialog windows too.
 */
@Composable
private fun startupDone(): Boolean {
    var done by remember { mutableStateOf(false) }
    if (!done) LaunchedEffect(Unit) {
        withFrameNanos { } // first frame drawn
        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { c ->
            val queue = android.os.Looper.myQueue()
            val idle = android.os.MessageQueue.IdleHandler {
                c.resumeWith(Result.success(Unit))
                false
            }
            queue.addIdleHandler(idle)
            c.invokeOnCancellation { queue.removeIdleHandler(idle) }
        }
        done = true
    }
    return done
}
