package com.example.ardroid.ui.screens

import androidx.compose.material.icons.filled.MenuBook
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.pointer.PointerEventPass
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import com.example.ardroid.editor.CodeFolding
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.BuildResult
import com.example.ardroid.core.model.DiagnosticSeverity
import com.example.ardroid.core.model.PlatformFamily
import com.example.ardroid.core.model.ProjectFileItem
import com.example.ardroid.core.model.UsbDeviceEntry
import com.example.ardroid.editor.CodeEditorEngine
import com.example.ardroid.boardmanager.BoardOptionsState
import com.example.ardroid.uploader.UploadUiState
import com.example.ardroid.editor.EditorKey
import com.example.ardroid.editor.EditorKeyEngine
import com.example.ardroid.editor.EditorTab
import com.example.ardroid.editor.KeyAction
import com.example.ardroid.editor.KeyCommand
import com.example.ardroid.storage.IdeSettings
import com.example.ardroid.storage.ProjectEntity
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SyntaxColorsDark
import com.example.ui.theme.SyntaxColorsLight
import kotlinx.coroutines.awaitCancellation

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun EditorScreen(
    project: ProjectEntity?,
    files: List<ProjectFileItem>,
    openTabs: List<EditorTab>,
    activeTabPath: String?,
    boards: List<BoardSpec>,
    usbDevices: List<UsbDeviceEntry>,
    selectedUsbDeviceId: Int?,
    settings: IdeSettings,
    isBuilding: Boolean,
    isUploading: Boolean,
    uploadProgress: Float,
    liveBuildLog: String,
    lastBuildResult: BuildResult?,
    onOpenTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onUpdateCode: (String, Int) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSaveAll: () -> Unit,
    onCreateFileOrFolder: (String, Boolean) -> Unit,
    onDeleteFile: (String) -> Unit,
    onSelectBoard: (BoardSpec) -> Unit,
    onCompile: () -> Unit,
    onStopBuild: () -> Unit,
    onUpload: (Uri?) -> Unit,
    onToggleFold: (Int) -> Unit,
    onClearOutput: () -> Unit = {},
    boardOptions: BoardOptionsState? = null,
    onOpenBoardOptions: () -> Unit = {},
    onDismissBoardOptions: () -> Unit = {},
    onSaveBoardOptions: (Map<String, String>) -> Unit = {},
    uploadUi: UploadUiState? = null,
    onDismissUpload: () -> Unit = {},
    onRefreshUsb: () -> Unit = {},
    onSelectUsb: (Int) -> Unit = {},
    onRequestUsbPermission: (Int) -> Unit = {},
    exportItems: List<com.example.ardroid.uploader.FirmwareExporter.ExportItem> = emptyList(),
    onExport: (com.example.ardroid.uploader.FirmwareExporter.ExportItem, Uri) -> Unit = { _, _ -> },
    focusMode: Boolean = false,
    onToggleFocus: () -> Unit = {},
    exampleGroups: List<com.example.ardroid.examples.ExampleGroup>? = null,
    onOpenExamples: () -> Unit = {},
    onDismissExamples: () -> Unit = {},
    onPickExample: (com.example.ardroid.examples.ExampleSketch) -> Unit = {},
    onUploadBinary: (Uri, Int?, Uri?) -> Unit = { _, _, _ -> },
    onRebuild: () -> Unit = {},
    onClearBuildCache: () -> Unit = {},
    outputFolderLabel: String? = null,
    onSetOutputFolder: (Uri?) -> Unit = {},
    onSaveSketchToFolder: () -> Unit = {},
    onExportLibraries: () -> Unit = {},
) {
    if (project == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Open or create a project in the Projects tab to start coding.")
        }
        return
    }

    val activeBoard = boards.firstOrNull { it.id == project.targetBoardId }
    val activeTab = openTabs.firstOrNull { it.relativePath == activeTabPath }
    val connectedUsb = usbDevices.firstOrNull { it.deviceId == selectedUsbDeviceId }

    // Markdown files open rendered; these are the ones switched to source editing.
    var markdownEditing by remember(project.id) { mutableStateOf(emptySet<String>()) }
    var showBoardPicker by remember { mutableStateOf(false) }
    var showSearchBar by remember { mutableStateOf(false) }
    var showExplorerSheet by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showExplorerPane by rememberSaveable { mutableStateOf(true) }
    var consoleVisible by rememberSaveable { mutableStateOf(false) }
    var consoleHeightDp by rememberSaveable { mutableStateOf(210f) }
    var consoleExpanded by remember { mutableStateOf(false) }
    var kbPinned by rememberSaveable { mutableStateOf(false) }
    // Precompiled-file upload: the picked file waits here while the user chooses the flash address.
    var pendingBinary by remember { mutableStateOf<Pair<Uri, String>?>(null) }

    var showUsbDialog by remember { mutableStateOf(false) }

    // Floating code keyboard
    var showKeyboard by rememberSaveable { mutableStateOf(false) }
    // The code keyboard replaces the Android keyboard: it stays hidden while the code keyboard is open.
    // The keyboard button on the code keyboard can still switch the system keyboard back on.
    var hideSystemKeyboard by rememberSaveable { mutableStateOf(true) }
    val keyQueue = remember { mutableStateListOf<KeyCommand>() }
    var keySeq by remember { mutableStateOf(0L) }
    val systemKeyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(consoleExpanded, showKeyboard, activeTabPath) { keyQueue.clear() }
    LaunchedEffect(showKeyboard, hideSystemKeyboard) { if (showKeyboard && hideSystemKeyboard) systemKeyboard?.hide() }
    var showNewFileDialog by remember { mutableStateOf<Boolean?>(null) } // true=dir, false=file

    val picoTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        onUpload(treeUri)
    }
    // Pico + precompiled .uf2: pick the BOOTSEL drive, then flash the file chosen earlier.
    val picoBinaryTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        val pb = pendingBinary
        if (pb != null && treeUri != null) onUploadBinary(pb.first, null, treeUri)
        pendingBinary = null
    }
    val isPicoBoard = activeBoard?.family == PlatformFamily.RP_PICO || activeBoard?.family == PlatformFamily.RP_PICO2
    val binaryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            pendingBinary = uri to (uri.lastPathSegment?.substringAfterLast('/') ?: "selected file")
            // Pico: no address to choose, go straight to selecting the BOOTSEL drive.
            if (isPicoBoard) picoBinaryTreeLauncher.launch(null)
        }
    }
    val outputFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> if (uri != null) onSetOutputFolder(uri) }

    Box(modifier = Modifier.fillMaxSize()) {
    Column(modifier = Modifier.fillMaxSize()) {
        // Top IDE Toolbar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // Board selector (shrinks instead of pushing other buttons off screen)
                    Box(modifier = Modifier.weight(1f, fill = false)) {
                        AssistChip(
                            onClick = { showBoardPicker = true },
                            label = {
                                Text(
                                    activeBoard?.name ?: project.targetBoardId,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingIcon = {
                                Icon(Icons.Default.Memory, contentDescription = "Select Target Board", modifier = Modifier.size(16.dp))
                            },
                            modifier = Modifier.testTag("select_board_chip"),
                        )
                        GroupedBoardMenu(
                            expandedMenu = showBoardPicker,
                            boards = boards,
                            activeBoard = activeBoard,
                            onDismiss = { showBoardPicker = false },
                            onSelect = { b ->
                                onSelectBoard(b)
                                showBoardPicker = false
                            },
                        )
                    }

                    // USB status: icon only, green when a board is selected
                    IconButton(
                        onClick = { showUsbDialog = true },
                        modifier = Modifier.testTag("usb_chip"),
                    ) {
                        Icon(
                            Icons.Default.Usb,
                            contentDescription = connectedUsb?.let { "USB: ${it.productName}" } ?: "No USB - tap to connect",
                            tint = if (connectedUsb != null) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    // Landscape has room to spare: show the common actions instead of hiding them in the menu.
                    if (LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.End) {
                            @Composable
                            fun action(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
                                IconButton(onClick = onClick, enabled = enabled) { Icon(icon, contentDescription = label) }
                            }
                            action(Icons.AutoMirrored.Filled.Undo, "Undo", activeTab?.undoStack?.isNotEmpty() == true) { onUndo() }
                            action(Icons.AutoMirrored.Filled.Redo, "Redo", activeTab?.redoStack?.isNotEmpty() == true) { onRedo() }
                            action(Icons.Default.Save, "Save all") { onSaveAll() }
                            action(Icons.Default.FindReplace, "Find and replace") { showSearchBar = !showSearchBar }
                            action(Icons.Default.Keyboard, "Code keyboard") { showKeyboard = !showKeyboard }
                            action(Icons.Default.Tune, "Board options") { onOpenBoardOptions() }
                            action(Icons.Default.MenuBook, "Examples") { onOpenExamples() }
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }

                    // Compile / Stop
                    if (isBuilding) {
                        Button(
                            onClick = onStopBuild,
                            modifier = Modifier.testTag("stop_compile_button"),
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = "Stop Build", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Stop")
                        }
                    } else {
                        Button(
                            onClick = {
                                onCompile()
                                consoleVisible = true
                            },
                            modifier = Modifier.testTag("compile_button"),
                        ) {
                            Icon(Icons.Default.Build, contentDescription = "Compile Firmware", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Compile")
                        }
                    }

                    // Upload
                    AssistChip(
                        onClick = {
                            if (isPicoBoard) {
                                picoTreeLauncher.launch(null)
                            } else if (connectedUsb == null) {
                                showUsbDialog = true
                            } else {
                                onUpload(null)
                            }
                        },
                        enabled = !isUploading && !isBuilding,
                        label = { Text(if (isUploading) "Uploading..." else "Upload") },
                        leadingIcon = {
                            Icon(Icons.Default.Upload, contentDescription = "Upload Firmware", modifier = Modifier.size(16.dp))
                        },
                        modifier = Modifier.testTag("upload_button"),
                    )

                    // Everything else lives in one menu
                    Box {
                        IconButton(onClick = { showMoreMenu = true }, modifier = Modifier.testTag("more_menu_button")) {
                            Icon(Icons.Default.MoreVert, contentDescription = "More actions")
                        }
                        DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                            @Composable
                            fun item(label: String, enabled: Boolean = true, action: () -> Unit) {
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    enabled = enabled,
                                    onClick = { showMoreMenu = false; action() },
                                )
                            }
                            item("Undo", activeTab?.undoStack?.isNotEmpty() == true) { onUndo() }
                            item("Redo", activeTab?.redoStack?.isNotEmpty() == true) { onRedo() }
                            item("Save all") { onSaveAll() }
                            item("Find & replace") { showSearchBar = !showSearchBar }
                            HorizontalDivider()
                            item(if (showKeyboard) "Hide code keyboard" else "Show code keyboard") { showKeyboard = !showKeyboard }
                            item("Board options (partitions, PSRAM, ...)") { onOpenBoardOptions() }
                            item("Examples ...") { onOpenExamples() }
                            item("Upload precompiled file ...") { binaryPicker.launch(arrayOf("*/*")) }
                            HorizontalDivider()
                            item("Rebuild (ignore build cache)", enabled = !isBuilding) {
                                onRebuild()
                                consoleVisible = true
                            }
                            item("Clear build cache") { onClearBuildCache() }
                            HorizontalDivider()
                            item(if (outputFolderLabel == null) "Choose output folder ..." else "Output folder: $outputFolderLabel (change)") {
                                outputFolderPicker.launch(null)
                            }
                            item("Save sketch to output folder", enabled = outputFolderLabel != null) { onSaveSketchToFolder() }
                            item("Copy libraries to output folder", enabled = outputFolderLabel != null) { onExportLibraries() }
                            item("Stop using output folder", enabled = outputFolderLabel != null) { onSetOutputFolder(null) }
                            HorizontalDivider()
                            item(if (showExplorerPane) "Hide file panel" else "Show file panel") { showExplorerPane = !showExplorerPane }
                            item(if (focusMode) "Leave focus mode (show app bars)" else "Focus mode (bigger editor)") { onToggleFocus() }
                        }
                    }
                }

                if (isBuilding || isUploading) {
                    LinearProgressIndicator(
                        progress = { if (isUploading) uploadProgress else 0.5f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Open Tabs Bar
        if (openTabs.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(openTabs, key = { it.relativePath }) { tab ->
                    val selected = tab.relativePath == activeTabPath
                    Surface(
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.clickable { onOpenTab(tab.relativePath) },
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (tab.isDirty) "${tab.fileName} *" else tab.fileName,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                            )
                            IconButton(
                                onClick = { onCloseTab(tab.relativePath) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Close tab", modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }
            }
        }

        // Search & Replace Bar
        if (showSearchBar && activeTab != null) {
            SearchReplaceBar(
                source = activeTab.content,
                onReplaceAll = { find, replace ->
                    if (find.isNotEmpty()) {
                        onUpdateCode(activeTab.content.replace(find, replace), activeTab.cursorOffset)
                    }
                },
                onJumpToOffset = { offset ->
                    onUpdateCode(activeTab.content, offset)
                },
            )
        }

        // Workspace: [file panel | editor] on top, resizable console below, thin status bar, pinned keyboard.
        BoxWithConstraints(modifier = Modifier.weight(1f)) {
            val isWideTablet = maxWidth >= 820.dp
            val totalH = maxHeight.value
            Column(modifier = Modifier.fillMaxSize()) {
                Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (isWideTablet && showExplorerPane) {
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.width(230.dp).fillMaxHeight(),
                        ) {
                            FileExplorerPane(
                                projectName = project.name,
                                files = files,
                                activeFile = activeTabPath,
                                onSelectFile = onOpenTab,
                                onNewFile = { showNewFileDialog = false },
                                onNewFolder = { showNewFileDialog = true },
                                onDeleteFile = onDeleteFile,
                            )
                        }
                        HorizontalDivider(modifier = Modifier.width(1.dp).fillMaxHeight())
                    }
                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        if (!(consoleVisible && consoleExpanded)) {
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    val isMarkdown = activeTab != null &&
                                        activeTab.fileName.substringAfterLast('.').lowercase() in setOf("md", "markdown")
                                    if (activeTab != null && isMarkdown && activeTab.relativePath !in markdownEditing) {
                                        MarkdownPreview(
                                            markdown = activeTab.content,
                                            projectRoot = java.io.File(project.rootPath),
                                            relativePath = activeTab.relativePath,
                                            dark = settings.darkTheme,
                                            onOpenFile = onOpenTab,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        CodeEditorPane(
                                            tab = activeTab,
                                            settings = settings,
                                            onUpdateCode = onUpdateCode,
                                            onToggleFold = onToggleFold,
                                            keyQueue = keyQueue,
                                            suppressSystemKeyboard = showKeyboard && (hideSystemKeyboard || kbPinned),
                                            onUndo = onUndo,
                                            onRedo = onRedo,
                                        )
                                    }
                                    if (activeTab != null && isMarkdown) {
                                        val path = activeTab.relativePath
                                        val windowContext = androidx.compose.ui.platform.LocalContext.current
                                        Row(
                                            modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Button(
                                                onClick = {
                                                    // The window reads the file from disk, so save pending edits first.
                                                    onSaveAll()
                                                    com.example.openMarkdownWindow(windowContext, project.rootPath, path)
                                                },
                                            ) {
                                                Text("Open in new window")
                                            }
                                            Button(
                                                onClick = {
                                                    markdownEditing = if (path in markdownEditing) markdownEditing - path else markdownEditing + path
                                                },
                                            ) {
                                                Text(if (path in markdownEditing) "Preview" else "Edit")
                                            }
                                        }
                                    }
                            }
                        }

                                if (consoleVisible) {
                                    ConsoleResizeHandle(
                                        onDragDp = { dy -> consoleHeightDp = (consoleHeightDp - dy).coerceIn(90f, (totalH - 90f).coerceAtLeast(120f)) },
                                        onDoubleTap = { consoleExpanded = !consoleExpanded },
                                    )
                                    Box(
                                        modifier = (if (consoleExpanded) Modifier.weight(1f) else Modifier.height(minOf(consoleHeightDp, maxOf(90f, totalH * 0.45f)).dp))
                                            .fillMaxWidth(),
                                    ) {
                                        BuildConsolePane(
                                            liveLog = liveBuildLog,
                                            buildResult = lastBuildResult,
                                            expanded = consoleExpanded,
                                            onToggleExpand = { consoleExpanded = !consoleExpanded },
                                            onClose = { consoleVisible = false; consoleExpanded = false },
                                            exportItems = exportItems,
                                            onExport = onExport,
                                            onClear = onClearOutput,
                                            onDiagnosticClick = { file, _ ->
                                                val match = files.firstOrNull { it.name == file || it.relativePath.endsWith(file) }
                                                if (match != null) {
                                                    onOpenTab(match.relativePath)
                                                    consoleExpanded = false
                                                }
                                            },
                                        )
                                    }
                                }
                    }
                }

                // Thin status bar: file panel + console toggles
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { if (isWideTablet) showExplorerPane = !showExplorerPane else showExplorerSheet = true },
                            modifier = Modifier.testTag("phone_files_button"),
                        ) {
                            Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isWideTablet && showExplorerPane) "Hide files" else "Files (${files.size})")
                        }
                        TextButton(
                            onClick = { consoleVisible = !consoleVisible; if (!consoleVisible) consoleExpanded = false },
                            modifier = Modifier.testTag("phone_console_button"),
                        ) {
                            Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            val diagCount = lastBuildResult?.diagnostics?.size ?: 0
                            Text(
                                when {
                                    consoleVisible -> "Hide console"
                                    diagCount > 0 -> "Console ($diagCount issues)"
                                    else -> "Console"
                                }
                            )
                        }
                    }
                }
            }
        }

        // Pinned keyboard: docked under the editor so it never covers the code.
        if (showKeyboard && kbPinned) {
            FloatingKeyboard(
                onKey = { key, extend ->
                    keySeq += 1
                    keyQueue.add(KeyCommand(keySeq, key, extend))
                },
                systemKeyboardHidden = true,
                onToggleSystemKeyboard = {},
                onClose = { showKeyboard = false },
                pinned = true,
                onTogglePin = { kbPinned = false },
            )
        }
    }

    if (showUsbDialog) {
        UsbDevicesDialog(
            devices = usbDevices,
            selectedDeviceId = selectedUsbDeviceId,
            onSelect = onSelectUsb,
            onRequestPermission = onRequestUsbPermission,
            onRefresh = onRefreshUsb,
            onDismiss = { showUsbDialog = false },
        )
    }

    uploadUi?.let { st -> UploadProgressDialog(state = st, onDismiss = onDismissUpload) }

    boardOptions?.let { opts ->
        BoardOptionsDialog(state = opts, onDismiss = onDismissBoardOptions, onSave = onSaveBoardOptions)
    }

    if (showKeyboard && !kbPinned) {
        FloatingKeyboard(
            onKey = { key, extend ->
                keySeq += 1
                keyQueue.add(KeyCommand(keySeq, key, extend))
            },
            systemKeyboardHidden = hideSystemKeyboard,
            onToggleSystemKeyboard = {
                hideSystemKeyboard = !hideSystemKeyboard
                if (hideSystemKeyboard) systemKeyboard?.hide()
            },
            onClose = { showKeyboard = false },
            pinned = false,
            onTogglePin = {
                kbPinned = true
                systemKeyboard?.hide()
            },
        )
    }
    }

    if (showExplorerSheet) {
        ModalBottomSheet(onDismissRequest = { showExplorerSheet = false }) {
            Box(modifier = Modifier.height(360.dp)) {
                FileExplorerPane(
                    projectName = project.name,
                    files = files,
                    activeFile = activeTabPath,
                    onSelectFile = {
                        onOpenTab(it)
                        showExplorerSheet = false
                    },
                    onNewFile = { showNewFileDialog = false },
                    onNewFolder = { showNewFileDialog = true },
                    onDeleteFile = onDeleteFile,
                )
            }
        }
    }

    exampleGroups?.let { groups ->
        ExamplesDialog(groups = groups, onPick = onPickExample, onDismiss = onDismissExamples)
    }

    pendingBinary?.let { (uri, label) ->
        if (!isPicoBoard) {
            BinaryUploadDialog(
                family = activeBoard?.family,
                fileLabel = label,
                onConfirm = { offset ->
                    pendingBinary = null
                    onUploadBinary(uri, offset, null)
                },
                onDismiss = { pendingBinary = null },
            )
        }
    }

    showNewFileDialog?.let { isDir ->
        var pathInput by remember { mutableStateOf(if (isDir) "src" else "helpers.h") }
        AlertDialog(
            onDismissRequest = { showNewFileDialog = null },
            title = { Text(if (isDir) "New Folder" else "New Source / Header File") },
            text = {
                OutlinedTextField(
                    value = pathInput,
                    onValueChange = { pathInput = it },
                    label = { Text("Relative Path (e.g. sensor.cpp, include/cfg.h)") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    onCreateFileOrFolder(pathInput, isDir)
                    showNewFileDialog = null
                }) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewFileDialog = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun CodeEditorPane(
    tab: EditorTab?,
    settings: IdeSettings,
    onUpdateCode: (String, Int) -> Unit,
    onToggleFold: (Int) -> Unit,
    keyQueue: SnapshotStateList<KeyCommand>? = null,
    suppressSystemKeyboard: Boolean = false,
    onUndo: () -> Unit = {},
    onRedo: () -> Unit = {},
) {
    if (tab == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Select a file from the explorer to edit.")
        }
        return
    }

    val dark = settings.darkTheme
    val editorBg = if (dark) SyntaxColorsDark.EditorBg else SyntaxColorsLight.EditorBg
    val gutterBg = if (dark) SyntaxColorsDark.GutterBg else SyntaxColorsLight.GutterBg
    val plainColor = if (dark) SyntaxColorsDark.Plain else SyntaxColorsLight.Plain
    val commentColor = if (dark) SyntaxColorsDark.Comment else SyntaxColorsLight.Comment

    val (highlighted, folds) = remember(tab.content, dark) {
        CodeEditorEngine.highlightCode(tab.content, dark)
    }
    val matchingBracket = remember(tab.content, tab.cursorOffset) {
        CodeEditorEngine.findMatchingBracketIndex(tab.content, tab.cursorOffset)
    }
    val suggestions = remember(tab.content, tab.cursorOffset) {
        CodeEditorEngine.suggestCompletions(tab.content, tab.cursorOffset)
    }

    val lineCount = remember(tab.content) { tab.content.count { it == '\n' } + 1 }
    val foldRegions = remember(folds, lineCount) { CodeFolding.normalize(folds, lineCount) }
    // Folds saved from an earlier session only apply while the same line still starts a foldable block.
    val collapsedRegions = remember(foldRegions, tab.collapsedFoldStartLines) {
        CodeFolding.effectiveCollapsed(foldRegions, tab.collapsedFoldStartLines)
    }
    val visualTransformation = remember(highlighted, collapsedRegions, tab.content) {
        VisualTransformation { text ->
            CodeFolding.transform(tab.content, highlighted, collapsedRegions, commentColor)
        }
    }

    var textFieldValue by remember(tab.relativePath, tab.content) {
        mutableStateOf(TextFieldValue(tab.content, TextRange(tab.cursorOffset.coerceIn(0, tab.content.length))))
    }

    val clipboard = LocalClipboardManager.current
    val focusRequester = remember { FocusRequester() }

    // Apply queued floating-keyboard presses, in order.
    LaunchedEffect(keyQueue?.size) {
        val queue = keyQueue ?: return@LaunchedEffect
        while (queue.isNotEmpty()) {
            val cmd = queue.removeAt(0)
            val key = cmd.key
            val current = textFieldValue
            var next: androidx.compose.ui.text.input.TextFieldValue? = null
            if (key is EditorKey.Act) {
                when (key.action) {
                    KeyAction.Undo -> { onUndo(); continue }
                    KeyAction.Redo -> { onRedo(); continue }
                    KeyAction.Copy -> {
                        clipboard.setText(AnnotatedString(EditorKeyEngine.copyText(current)))
                        continue
                    }
                    KeyAction.Cut -> {
                        clipboard.setText(AnnotatedString(EditorKeyEngine.copyText(current)))
                        next = EditorKeyEngine.cut(current)
                    }
                    KeyAction.Paste -> {
                        val clip = clipboard.getText()?.text
                        if (clip.isNullOrEmpty()) continue
                        next = EditorKeyEngine.paste(current, clip)
                    }
                    else -> {}
                }
            }
            val result = next ?: EditorKeyEngine.apply(current, key, cmd.extendSelection, settings.tabSize, 12)
            textFieldValue = result
            onUpdateCode(result.text, result.selection.end)
            // With the system keyboard hidden nothing else gives the field focus, so the caret would vanish.
            if (suppressSystemKeyboard) runCatching { focusRequester.requestFocus() }
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(editorBg)) {
        // Autocomplete + bracket match strip
        if (suggestions.isNotEmpty() || matchingBracket != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .background(gutterBg)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (matchingBracket != null) {
                    val matchLine = tab.content.substring(0, matchingBracket).count { it == '\n' } + 1
                    Text(
                        text = "Match L$matchLine",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                suggestions.forEach { comp ->
                    AssistChip(
                        onClick = {
                            val cur = textFieldValue.selection.start.coerceIn(0, tab.content.length)
                            var start = cur
                            while (start > 0 && (tab.content[start - 1].isLetterOrDigit() || tab.content[start - 1] in "_.#")) {
                                start--
                            }
                            val replaced = tab.content.substring(0, start) + comp + tab.content.substring(cur)
                            val nextCursor = start + comp.length
                            textFieldValue = TextFieldValue(replaced, TextRange(nextCursor))
                            onUpdateCode(replaced, nextCursor)
                        },
                        label = { Text(comp, fontFamily = MonoFontFamily) },
                    )
                }
            }
        }

        val scrollV = rememberScrollState()
        val scrollH = rememberScrollState()
        val fontSize = settings.editorFontSizeSp.sp
        val lineHeight = (settings.editorFontSizeSp + 6).sp
        // Same line metrics for the gutter and the text field: every line is exactly lineHeight tall. The old
        // gutter drew one Text per line, and each of those trimmed its own top/bottom, so the numbers drifted
        // further above the code with every line until they seemed to stop.
        val lineStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
        val visible = remember(lineCount, collapsedRegions) { CodeFolding.visibleLines(lineCount, collapsedRegions) }
        val foldStartLines = remember(foldRegions) { foldRegions.map { it.startLine }.toSet() }

        Row(
            modifier = Modifier
                .weight(1f)
                // A tap must never scroll the code upward: Compose brings the top of a tall
                // text field (or the old cursor) into view when it takes focus.
                .pointerInput(scrollV) {
                    coroutineScope {
                        awaitEachGesture {
                            val down = awaitFirstDown(false, PointerEventPass.Initial)
                            val y = scrollV.value
                            var moved = false
                            do {
                                val change = awaitPointerEvent(PointerEventPass.Initial).changes.first()
                                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                            } while (change.pressed)
                            if (!moved) launch {
                                repeat(30) {
                                    withFrameNanos { }
                                    if (scrollV.value < y) scrollV.scrollTo(y)
                                }
                            }
                        }
                    }
                }
                .verticalScroll(scrollV),
        ) {
            if (settings.showLineNumbers) {
                val numberText = remember(visible) { visible.joinToString("\n") { (it + 1).toString() } }
                val rowDp = with(LocalDensity.current) { lineHeight.toDp() }
                Row(
                    modifier = Modifier
                        .background(gutterBg)
                        .padding(start = 4.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                ) {
                    // Fold markers: one clickable cell per foldable line, spaced by whole visible rows.
                    Column(modifier = Modifier.width(18.dp)) {
                        var prevRow = 0
                        visible.forEachIndexed { row, line ->
                            if (line in foldStartLines) {
                                if (row > prevRow) Spacer(Modifier.height(rowDp * (row - prevRow)))
                                val collapsed = line in tab.collapsedFoldStartLines
                                Box(
                                    modifier = Modifier
                                        .height(rowDp)
                                        .width(18.dp)
                                        .clickable { onToggleFold(line) }
                                        .testTag("fold_marker_${line + 1}"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        if (collapsed) Icons.Default.KeyboardArrowRight else Icons.Default.KeyboardArrowDown,
                                        contentDescription = if (collapsed) "Unfold line ${line + 1}" else "Fold line ${line + 1}",
                                        modifier = Modifier.size(14.dp),
                                        tint = if (collapsed) MaterialTheme.colorScheme.primary else commentColor,
                                    )
                                }
                                prevRow = row + 1
                            }
                        }
                    }
                    Text(
                        text = numberText,
                        textAlign = TextAlign.End,
                        style = TextStyle(
                            fontFamily = MonoFontFamily,
                            fontSize = fontSize,
                            lineHeight = lineHeight,
                            lineHeightStyle = lineStyle,
                            color = commentColor,
                        ),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(scrollH)
                    .padding(10.dp),
            ) {
                val editorField: @Composable () -> Unit = {
                    BasicTextField(
                        value = textFieldValue,
                        onValueChange = { nextVal ->
                            textFieldValue = nextVal
                            onUpdateCode(nextVal.text, nextVal.selection.start)
                        },
                        textStyle = TextStyle(
                            fontFamily = MonoFontFamily,
                            fontSize = fontSize,
                            lineHeight = lineHeight,
                            lineHeightStyle = lineStyle,
                            color = plainColor,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        visualTransformation = visualTransformation,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .testTag("code_editor_textfield"),
                    )
                }
                if (suppressSystemKeyboard) {
                    // Swallow the platform text-input session: the floating keyboard types instead of the system IME.
                    InterceptPlatformTextInput(
                        interceptor = PlatformTextInputInterceptor { _, _ -> awaitCancellation() },
                        content = editorField,
                    )
                } else {
                    editorField()
                }
            }
        }
    }
}

@Composable
private fun FileExplorerPane(
    projectName: String,
    files: List<ProjectFileItem>,
    activeFile: String?,
    onSelectFile: (String) -> Unit,
    onNewFile: () -> Unit,
    onNewFolder: () -> Unit,
    onDeleteFile: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize().padding(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = projectName,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row {
                IconButton(onClick = onNewFile, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Add, contentDescription = "New File", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onNewFolder, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = "New Folder", modifier = Modifier.size(18.dp))
                }
            }
        }
        HorizontalDivider()
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(files, key = { it.relativePath }) { item ->
                val selected = item.relativePath == activeFile
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !item.isDirectory) { onSelectFile(item.relativePath) }
                        .background(
                            if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                            else MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                        )
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (item.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = if (item.isDirectory) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = item.relativePath,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = { onDeleteFile(item.relativePath) },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete file", modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }
}

private val ERROR_LINE_REGEX = Regex(
    """(?i)\berror\b|undefined reference|multiple definition|\bfailed\b|\bfatal\b|cannot |no such file|not supported|in function"""
)

/** Compiler/linker error lines from the raw log plus parsed error diagnostics, de-duplicated, as plain text. */
private fun extractErrorText(liveLog: String, buildResult: BuildResult?): String {
    val fromLog = liveLog.lineSequence().filter { ERROR_LINE_REGEX.containsMatchIn(it) }.toList()
    val fromDiagnostics = buildResult?.diagnostics.orEmpty()
        .filter { it.severity == DiagnosticSeverity.ERROR }
        .map { "${it.file}:${it.line}:${it.column}: error: ${it.message}" }
        .filter { d -> fromLog.none { it.contains(d.substringAfter("error: ")) } }
    val all = fromLog + fromDiagnostics
    // No recognisable error lines (e.g. a crash): fall back to the end of the log, where the cause usually is.
    return if (all.isEmpty()) liveLog.lineSequence().toList().takeLast(40).joinToString("\n") else all.joinToString("\n")
}

/** Drag bar between editor and console (drag = resize like a window, double tap = maximize / restore). */
@Composable
private fun ConsoleResizeHandle(onDragDp: (Float) -> Unit, onDoubleTap: () -> Unit) {
    val density = LocalDensity.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .pointerInput(Unit) {
                detectVerticalDragGestures { change, dy ->
                    change.consume()
                    onDragDp(dy / density.density)
                }
            }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onDoubleTap() }) }
            .testTag("console_resize_handle"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(48.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.outline),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BuildConsolePane(
    liveLog: String,
    buildResult: BuildResult?,
    onDiagnosticClick: (String, Int) -> Unit,
    onClear: () -> Unit = {},
    expanded: Boolean = false,
    onToggleExpand: (() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    exportItems: List<com.example.ardroid.uploader.FirmwareExporter.ExportItem> = emptyList(),
    onExport: (com.example.ardroid.uploader.FirmwareExporter.ExportItem, Uri) -> Unit = { _, _ -> },
) {
    var exportMenuOpen by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<com.example.ardroid.uploader.FirmwareExporter.ExportItem?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val item = pendingExport
        if (uri != null && item != null) onExport(item, uri)
        pendingExport = null
    }
    val clipboard = LocalClipboardManager.current
    var copiedLabel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(copiedLabel) {
        if (copiedLabel != null) {
            kotlinx.coroutines.delay(1500)
            copiedLabel = null
        }
    }
    fun copy(text: String, label: String) {
        clipboard.setText(AnnotatedString(text))
        copiedLabel = label
    }

    var showDiagnostics by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
            TextButton(onClick = onClear, enabled = liveLog.isNotBlank(), modifier = Modifier.testTag("clear_console")) {
                Text("Clear", style = MaterialTheme.typography.labelMedium)
            }
            TextButton(
                onClick = { copy(liveLog, "Log copied") },
                enabled = liveLog.isNotBlank(),
                modifier = Modifier.testTag("copy_console_all"),
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Copy", style = MaterialTheme.typography.labelMedium)
            }
            TextButton(
                onClick = { copy(extractErrorText(liveLog, buildResult), "Errors copied") },
                enabled = liveLog.isNotBlank() || (buildResult?.diagnostics?.isNotEmpty() == true),
                modifier = Modifier.testTag("copy_console_errors"),
            ) {
                Icon(Icons.Default.Error, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Errors", style = MaterialTheme.typography.labelMedium)
            }
            Box {
                TextButton(
                    onClick = { exportMenuOpen = true },
                    enabled = exportItems.isNotEmpty(),
                    modifier = Modifier.testTag("export_binary"),
                ) {
                    Text("Export", style = MaterialTheme.typography.labelMedium)
                }
                DropdownMenu(expanded = exportMenuOpen, onDismissRequest = { exportMenuOpen = false }) {
                    exportItems.forEach { item ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(item.label, style = MaterialTheme.typography.bodyMedium)
                                    Text(item.detail, style = MaterialTheme.typography.labelSmall)
                                }
                            },
                            onClick = {
                                exportMenuOpen = false
                                pendingExport = item
                                exportLauncher.launch(item.fileName)
                            },
                        )
                    }
                }
            }
            }
            copiedLabel?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
            }
            if (buildResult != null) {
                Text(
                    text = if (buildResult.success) "OK ${buildResult.durationMs} ms" else "FAILED",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (buildResult.success) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                )
            }
            if (onToggleExpand != null) {
                IconButton(onClick = onToggleExpand, modifier = Modifier.size(36.dp).testTag("toggle_console_expand")) {
                    Icon(
                        if (expanded) Icons.Default.UnfoldLess else Icons.Default.UnfoldMore,
                        contentDescription = if (expanded) "Restore console size" else "Maximize console",
                    )
                }
            }
            if (onClose != null) {
                IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Hide console")
                }
            }
        }

        // The same messages are already in the log below, so the issue list is folded away until asked for.
        val diags = buildResult?.diagnostics.orEmpty()
        if (diags.isNotEmpty()) {
            val errors = diags.count { it.severity == DiagnosticSeverity.ERROR }
            val warnings = diags.size - errors
            TextButton(onClick = { showDiagnostics = !showDiagnostics }) {
                Icon(
                    if (showDiagnostics) Icons.Default.UnfoldLess else Icons.Default.UnfoldMore,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("$errors error(s), $warnings warning(s) - tap to jump to the line", style = MaterialTheme.typography.labelMedium)
            }
            if (showDiagnostics) {
                LazyColumn(modifier = Modifier.heightIn(max = if (expanded) 180.dp else 90.dp)) {
                    items(diags) { diag ->
                        val line = "${diag.file}:${diag.line}: ${diag.message}"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { onDiagnosticClick(diag.file, diag.line) },
                                    onLongClick = { copy(line, "Line copied") },
                                )
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (diag.severity == DiagnosticSeverity.ERROR) Icons.Default.Error else Icons.Default.Warning,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = if (diag.severity == DiagnosticSeverity.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = if (expanded) Int.MAX_VALUE else 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
        }

        val consoleScroll = rememberScrollState()
        // Selectable: long-press and drag to copy any part of the log.
        SelectionContainer(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Text(
                text = liveLog.ifBlank { "Press Compile to run the local ARDROID build pipeline." },
                style = TextStyle(
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(consoleScroll)
                    .testTag("build_console_output"),
            )
        }
    }
}

@Composable
private fun SearchReplaceBar(
    source: String,
    onReplaceAll: (String, String) -> Unit,
    onJumpToOffset: (Int) -> Unit,
) {
    var findQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    val matches = remember(source, findQuery) { CodeEditorEngine.findMatches(source, findQuery) }

    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = findQuery,
                onValueChange = { findQuery = it },
                label = { Text("Find (${matches.size})") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = replaceQuery,
                onValueChange = { replaceQuery = it },
                label = { Text("Replace") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = { matches.firstOrNull()?.let { onJumpToOffset(it.start) } },
                enabled = matches.isNotEmpty(),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Find next")
            }
            TextButton(onClick = { onReplaceAll(findQuery, replaceQuery) }, enabled = matches.isNotEmpty()) {
                Text("Replace")
            }
        }
    }
}
