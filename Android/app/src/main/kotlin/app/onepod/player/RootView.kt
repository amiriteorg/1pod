package app.onepod.player

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.activity.compose.BackHandler
import app.onepod.core.NavCommand
import app.onepod.core.Page
import app.onepod.core.PlayerSettings
import app.onepod.core.ShelfPlace
import kotlin.math.max

/** The screen is the player. Nothing is drawn around it, and the system bars stay out of the way. */
@Composable
fun RootView(model: AppModel) {
    val settings = model.navigation.settings
    // The system's Back does what MENU does: a page back. On the home menu it is not taken, so Back
    // leaves the app as it does anywhere, with the system's predictive animation from Android 14.
    val navigation = model.navigation
    BackHandler(enabled = navigation.page !is Page.Home || navigation.backStack.isNotEmpty()) {
        model.send(NavCommand.Menu)
    }
    RootView(settings = settings, wantsKeyboard = model.wantsKeyboard) { layout, place ->
        // The player is laid out in one place and at one size, and moved from there whole. Its text
        // keeps its size whatever the system's text size is; the sheets around it follow that.
        CompositionLocalProvider(LocalDensity provides playerDensity(LocalDensity.current)) {
            DeviceView(
                layout = layout,
                place = place,
                settings = settings,
                dimmed = model.dimmed,
                wantsKeyboard = model.wantsKeyboard,
                onWantsKeyboardChange = { model.wantsKeyboard = it },
                typedQuery = model.typedQuery,
                onTypedQueryChange = { model.typedQuery = it },
                submitSearch = { model.submitSearch() },
                wheelSteps = { model.wheelSteps(it) },
                send = { model.send(it) },
                centerDown = { model.centerDown() },
                lcdContent = { LCDScreens(model, layout.lcd.size) },
            )
        }
    }
    if (model.showCloudSetup) {
        val cloud = model.cloud
        CloudSetupSheet(
            signingIn = cloud.signingIn,
            note = cloud.note,
            account = cloud.account,
            onConnect = { cloud.connect(it) },
            onCancel = {
                cloud.cancelSignIn()
                model.showCloudSetup = false
            },
            onClose = { model.showCloudSetup = false },
        )
    }
    if (model.showServerSetup) {
        val server = model.server
        ServerSetupSheet(
            signingIn = server.signingIn,
            note = server.note,
            account = server.account,
            plexChoices = server.plexChoices,
            onConnect = { address, user, password -> server.connect(address, user, password) },
            onConnectPlex = { server.connectPlex() },
            onChoosePlex = { server.choosePlex(it) },
            onCancel = {
                server.cancelSignIn()
                model.showServerSetup = false
            },
            onClose = { model.showServerSetup = false },
        )
    }
    if (model.showLyricsSetup) {
        val lyrics = model.lyrics
        LyricsSetupSheet(
            checking = lyrics.checking,
            note = lyrics.note,
            server = model.navigation.settings.lyricsServer,
            onConnect = { lyrics.connect(it) },
            onCancel = {
                lyrics.cancelCheck()
                model.showLyricsSetup = false
            },
            onClose = { model.showLyricsSetup = false },
        )
    }
    if (model.showBookSetup) {
        val books = model.books
        BookSetupSheet(
            signingIn = books.signingIn,
            note = books.note,
            account = books.account,
            onConnect = { address, user, password -> books.connect(address, user, password) },
            onCancel = {
                books.cancelSignIn()
                model.showBookSetup = false
            },
            onClose = { model.showBookSetup = false },
            onSignedIn = {
                model.showBookSetup = false
                model.openBookPlace(ShelfPlace.root)
                model.keepBooksInStep()
            },
        )
    }
    model.links.asked?.let { request ->
        val links = model.links
        key(request) {
            LinkSheet(
                request = request,
                working = links.working,
                needsLogin = links.needsLogin,
                askedForLogin = links.askedForLogin,
                note = links.note,
                onAdd = { address, user, password -> links.resolve(address, user, password) { model.take(it) } },
                onCancel = { links.cancel() },
            )
        }
    }
    // Naming a playlist with a click wheel would be unkind, so the keyboard does it.
    if (model.renamingPlaylist != null) {
        RenameDialog(
            text = model.renameText,
            onTextChange = { model.renameText = it },
            onRename = { model.finishRename() },
            onCancel = { model.renamingPlaylist = null },
        )
    }
    Importers(model)
}

/**
 * The file and folder pickers, the Storage Access Framework's: several documents, one folder, or
 * a place to save the list of podcasts. Shown when the model asks for one; a pick goes to
 * `importPicked` or `saveExport`, and nothing happens when the picker is closed without one.
 */
@Composable
private fun Importers(model: AppModel) {
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked ->
        model.showFileImporter = false
        if (picked.isNotEmpty()) model.importPicked(Result.success(picked), asAudiobook = model.importAsAudiobook)
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { picked ->
        model.showFolderImporter = false
        if (picked != null) model.importPicked(Result.success(listOf(picked)), asAudiobook = model.importAsAudiobook)
    }
    LaunchedEffect(model.showFileImporter) {
        if (!model.showFileImporter) return@LaunchedEffect
        try {
            files.launch(if (model.importAsAudiobook) audioTypes else audioTypes + listTypes)
        } catch (_: ActivityNotFoundException) {
            model.showFileImporter = false
            model.importPicked(Result.failure(IllegalStateException("No document picker")))
        }
    }
    LaunchedEffect(model.showFolderImporter) {
        if (!model.showFolderImporter) return@LaunchedEffect
        try {
            folder.launch(null)
        } catch (_: ActivityNotFoundException) {
            model.showFolderImporter = false
            model.importPicked(Result.failure(IllegalStateException("No document picker")))
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { model.saveExport(it) }
    LaunchedEffect(model.exporting) {
        if (model.exporting == null) return@LaunchedEffect
        try {
            export.launch("1Pod podcasts.opml")
        } catch (_: ActivityNotFoundException) {
            model.exporting = null
            model.notice = "Could not save the list."
        }
    }
}

/** What the file picker offers: sound of any kind, and the files some phones do not call sound. */
private val audioTypes = arrayOf("audio/*", "application/ogg", "application/x-flac", "video/mp4")

/**
 * Playlists and lists of podcasts, which are added like songs. Few phones know an OPML file for
 * what it is, and call it XML or nothing in particular.
 */
private val listTypes = arrayOf(
    "application/x-mpegurl", "application/vnd.apple.mpegurl", "text/x-opml", "text/xml", "application/xml", "application/octet-stream",
)

/** The iPhone's alert for a playlist's name: a title, one field, Cancel and Rename. */
@Composable
private fun RenameDialog(text: String, onTextChange: (String) -> Unit, onRename: () -> Unit, onCancel: () -> Unit) {
    val style = SheetStyle(isSystemInDarkTheme())
    val field = remember { FocusRequester() }
    Dialog(onDismissRequest = onCancel) {
        Column(
            Modifier
                .width(270.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(style.cell),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText(
                "Rename Playlist",
                style = TextStyle(color = style.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(top = 20.dp, bottom = 14.dp),
            )
            Box(
                Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(7.dp))
                    .background(style.back),
            ) {
                SheetField(
                    style = style,
                    value = text,
                    onValueChange = onTextChange,
                    placeholder = "Name",
                    keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    actions = KeyboardActions(onDone = { onRename() }),
                    modifier = Modifier.focusRequester(field),
                )
            }
            Spacer(Modifier.height(20.dp))
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(style.rule))
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                AlertButton("Cancel", style, Modifier.weight(1f), onCancel)
                Box(Modifier.width(0.5.dp).fillMaxHeight().background(style.rule))
                AlertButton("Rename", style, Modifier.weight(1f), onRename, strong = true)
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
}

@Composable
private fun AlertButton(title: String, style: SheetStyle, modifier: Modifier, action: () -> Unit, strong: Boolean = false) {
    Box(
        modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = action),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(title, style = TextStyle(color = style.accent, fontSize = 17.sp, fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal))
    }
}

/**
 * Lays the player out on black, as wide as the phone allows between the camera cutout and the
 * system's gesture edges, and works out where it is put: lower for Position in Settings, and above
 * the keyboard while the model wants one. The player is laid out in one place and at one size and
 * moved from there whole, so `player` is handed both.
 *
 * The keyboard is read at where it is going (`imeAnimationTarget`), as the iPhone reads the frame
 * the keyboard will end at, so the player sets off with it rather than trailing it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RootView(
    settings: PlayerSettings,
    wantsKeyboard: Boolean,
    player: @Composable (layout: DeviceLayout, place: DeviceLayout.Place) -> Unit,
) {
    val density = LocalDensity.current
    val insets = WindowInsets.displayCutout.union(WindowInsets.systemBarsIgnoringVisibility).union(WindowInsets.mandatorySystemGestures)
    val top = insets.getTop(density).toFloat()
    val bottom = insets.getBottom(density).toFloat()
    // A keyboard for anything else is not the player's to answer.
    val keyboard = if (wantsKeyboard) WindowInsets.imeAnimationTarget.getBottom(density).toFloat() else 0f
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val canvas = with(density) { Size(maxWidth.toPx(), maxHeight.toPx()) }
        val layout = DeviceLayout.measure(canvas, density.density, top, bottom, settings.material)
        val seat = DeviceLayout.measure(canvas, density.density, top, max(bottom, keyboard), settings.material, lowered = settings.lowered)
        player(layout, layout.place(seat))
    }
}
