package com.example.ardroid.ui

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.BuildCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.automirrored.filled.MenuOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ardroid.extensions.ExtensionRegistry
import com.example.ardroid.ui.screens.BoardsScreen
import com.example.ardroid.ui.screens.EditorScreen
import com.example.ardroid.ui.screens.Ch32vToolsScreen
import com.example.ardroid.ui.screens.Stm8DebugScreen
import com.example.ardroid.ui.screens.Stm8ToolsScreen
import com.example.ardroid.ui.screens.ExtensionsScreen
import com.example.ardroid.ui.screens.LibrariesScreen
import com.example.ardroid.ui.screens.ProjectsScreen
import com.example.ardroid.ui.screens.SerialMonitorScreen
import com.example.ardroid.ui.screens.SettingsScreen
import com.example.ardroid.ui.screens.ToolchainsScreen
import com.example.ui.theme.ArdroidTheme
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable object ProjectsRoute
@Serializable object EditorRoute
@Serializable object BoardsRoute
@Serializable object LibrariesRoute
@Serializable object ToolchainsRoute
@Serializable object SerialRoute
@Serializable object SettingsRoute
@Serializable object ExtensionsRoute
@Serializable object Stm8ToolsRoute
@Serializable object Stm8DebugRoute
@Serializable object Ch32vToolsRoute

private data class NavItemSpec(
    val route: Any,
    val label: String,
    val icon: ImageVector,
    val testTag: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArdroidApp(
    viewModel: ArdroidViewModel = viewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val activeProject by viewModel.activeProject.collectAsStateWithLifecycle()
    val projectFiles by viewModel.projectFiles.collectAsStateWithLifecycle()
    val openTabs by viewModel.openTabs.collectAsStateWithLifecycle()
    val activeTabPath by viewModel.activeTabPath.collectAsStateWithLifecycle()
    val boards by viewModel.boards.collectAsStateWithLifecycle()
    val boardPackages by viewModel.boardPackages.collectAsStateWithLifecycle()
    val esp32MissingChipLibs by viewModel.esp32MissingChipLibs.collectAsStateWithLifecycle()
    val installedLibraries by viewModel.installedLibraries.collectAsStateWithLifecycle()
    val libraryConflicts by viewModel.libraryConflicts.collectAsStateWithLifecycle()
    val arduinoLibs by viewModel.librarySearchResults.collectAsStateWithLifecycle()
    val gitHubLibs by viewModel.gitHubResults.collectAsStateWithLifecycle()
    val libraryIndexCached by viewModel.libraryIndexCached.collectAsStateWithLifecycle()
    val toolchains by viewModel.toolchains.collectAsStateWithLifecycle()
    val capabilityReport by viewModel.capabilityReport.collectAsStateWithLifecycle()
    val api36PocReport by viewModel.api36PocReport.collectAsStateWithLifecycle()
    val isRunningPoc by viewModel.isRunningPoc.collectAsStateWithLifecycle()
    val usbDevices by viewModel.usbDevices.collectAsStateWithLifecycle()
    val selectedUsbDeviceId by viewModel.selectedUsbDeviceId.collectAsStateWithLifecycle()
    val serialMessages by viewModel.serialMessages.collectAsStateWithLifecycle()
    val serialConnected by viewModel.serialConnected.collectAsStateWithLifecycle()
    val serialPaused by viewModel.serialPaused.collectAsStateWithLifecycle()
    val serialStatus by viewModel.serialStatus.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    val isBuilding by viewModel.isBuilding.collectAsStateWithLifecycle()
    val liveBuildLog by viewModel.liveBuildLog.collectAsStateWithLifecycle()
    val lastBuildResult by viewModel.lastBuildResult.collectAsStateWithLifecycle()
    val boardOptions by viewModel.boardOptions.collectAsStateWithLifecycle()
    val uploadUi by viewModel.uploadUi.collectAsStateWithLifecycle()
    val isUploading by viewModel.isUploading.collectAsStateWithLifecycle()
    val uploadProgress by viewModel.uploadProgress.collectAsStateWithLifecycle()
    val packageTaskProgress by viewModel.packageTaskProgress.collectAsStateWithLifecycle()
    val packageTaskStatus by viewModel.packageTaskStatus.collectAsStateWithLifecycle()
    val storageSummary by viewModel.storageSummary.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val extensionTestOutput by viewModel.extensionTestOutput.collectAsStateWithLifecycle()
    val extensionTestRunning by viewModel.extensionTestRunning.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDest = navBackStackEntry?.destination
    val scope = rememberCoroutineScope()

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearSnackbar()
    }

    val allNavItems = remember {
        listOf(
            NavItemSpec(ProjectsRoute, "Projects", Icons.Default.Folder, "nav_projects"),
            NavItemSpec(EditorRoute, "Editor", Icons.Default.Code, "nav_editor"),
            NavItemSpec(BoardsRoute, "Boards", Icons.Default.Memory, "nav_boards"),
            NavItemSpec(LibrariesRoute, "Libraries", Icons.AutoMirrored.Filled.LibraryBooks, "nav_libraries"),
            NavItemSpec(ToolchainsRoute, "Toolchains", Icons.Default.BuildCircle, "nav_toolchains"),
            NavItemSpec(SerialRoute, "Serial", Icons.Default.Terminal, "nav_serial"),
            NavItemSpec(SettingsRoute, "Settings", Icons.Default.Settings, "nav_settings"),
            NavItemSpec(ExtensionsRoute, "Extensions", Icons.Default.Extension, "nav_extensions"),
        )
    }
    val phoneBottomItems = remember { allNavItems.take(4) + allNavItems[5] }

    fun navigateTo(route: Any) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    var railVisible by rememberSaveable { mutableStateOf(true) }
    var focusMode by rememberSaveable { mutableStateOf(false) }
    val exampleGroups by viewModel.exampleGroups.collectAsStateWithLifecycle()
    val outputFolderLabel by viewModel.outputFolderLabel.collectAsStateWithLifecycle()
    val onEditorRoute = currentDest?.hasRoute(EditorRoute::class) == true
    val hideChrome = focusMode && onEditorRoute

    val visibleBoards = remember(boards, settings.enabledExtensions) {
        boards.filter { ExtensionRegistry.isFamilyAvailable(it.family, settings.enabledExtensions) }
    }
    val activeBoardArch = boards.firstOrNull { it.id == activeProject?.targetBoardId }?.architecture ?: "avr"

    val baseDensity = LocalDensity.current
    val zoomedDensity = remember(baseDensity, settings.uiScalePercent) {
        Density(baseDensity.density * settings.uiScalePercent / 100f, baseDensity.fontScale)
    }
    CompositionLocalProvider(LocalDensity provides zoomedDensity) {
    ArdroidTheme(darkTheme = settings.darkTheme) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp
            // Focus mode also hides the phone's status and navigation bars (swipe from an edge to peek).
            val view = androidx.compose.ui.platform.LocalView.current
            val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
            androidx.compose.runtime.LaunchedEffect(hideChrome, windowFocused) {
                val window = (view.context as? android.app.Activity)?.window ?: return@LaunchedEffect
                val bars = androidx.core.view.WindowCompat.getInsetsController(window, view)
                val types = androidx.core.view.WindowInsetsCompat.Type.systemBars()
                if (hideChrome) {
                    bars.systemBarsBehavior =
                        androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    bars.hide(types)
                } else {
                    bars.show(types)
                }
            }

            val navActions = allNavItems.map { item ->
                StripAction(item.icon, item.label, currentDest?.hasRoute(item.route::class) == true) { navigateTo(item.route) }
            }
            val stripActions = if (hideChrome) {
                listOf(StripAction(Icons.Default.FullscreenExit, "Leave focus mode") { focusMode = false }) + navActions
            } else {
                navActions
            }

            CutoutFrame(stripActions) { usedByStrip ->
            val showRail = useRail && railVisible && !hideChrome && usedByStrip == null

            Scaffold(
                contentWindowInsets = usedByStrip?.let { WindowInsets.safeDrawing.exclude(it) } ?: WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    if (!hideChrome) TopAppBar(
                        navigationIcon = {
                            if (useRail && usedByStrip == null) {
                                IconButton(
                                    onClick = { railVisible = !railVisible },
                                    modifier = Modifier.testTag("toggle_sidebar"),
                                ) {
                                    Icon(
                                        if (railVisible) Icons.AutoMirrored.Filled.MenuOpen else Icons.Default.Menu,
                                        contentDescription = if (railVisible) "Hide sidebar" else "Show sidebar",
                                    )
                                }
                            }
                        },
                        title = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "ARDROID",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                activeProject?.let { proj ->
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = "/ ${proj.name}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        },
                        actions = {
                            if (!isOnline) {
                                Surface(
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.padding(end = 4.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.Default.CloudOff,
                                            contentDescription = "Offline Mode",
                                            modifier = Modifier.size(14.dp),
                                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            "Offline",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        )
                                    }
                                }
                            }
                            if (!useRail) {
                                IconButton(
                                    onClick = { navigateTo(ToolchainsRoute) },
                                    modifier = Modifier.testTag("topbar_toolchains_button"),
                                ) {
                                    Icon(Icons.Default.BuildCircle, contentDescription = "Toolchains")
                                }
                                IconButton(
                                    onClick = { navigateTo(ExtensionsRoute) },
                                    modifier = Modifier.testTag("topbar_extensions_button"),
                                ) {
                                    Icon(Icons.Default.Extension, contentDescription = "Extensions")
                                }
                                IconButton(
                                    onClick = { navigateTo(SettingsRoute) },
                                    modifier = Modifier.testTag("topbar_settings_button"),
                                ) {
                                    Icon(Icons.Default.Settings, contentDescription = "Settings")
                                }
                            }
                        },
                    )
                },
                bottomBar = {
                    if (!useRail && !hideChrome) {
                        NavigationBar {
                            phoneBottomItems.forEach { item ->
                                val selected = currentDest?.hasRoute(item.route::class) == true
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTo(item.route) },
                                    icon = { Icon(item.icon, contentDescription = item.label) },
                                    label = { Text(item.label, maxLines = 1) },
                                    modifier = Modifier.testTag(item.testTag),
                                )
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    if (showRail) {
                        NavigationRail(
                            modifier = Modifier.fillMaxHeight(),
                        ) {
                            androidx.compose.foundation.layout.Column(
                                Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),
                            ) {
                            allNavItems.forEach { item ->
                                val selected = currentDest?.hasRoute(item.route::class) == true
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { navigateTo(item.route) },
                                    icon = { Icon(item.icon, contentDescription = item.label) },
                                    label = { Text(item.label, maxLines = 1) },
                                    modifier = Modifier.testTag(item.testTag),
                                )
                            }
                        }
                    }
                    }

                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        if (!isOnline) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f))
                                    .padding(horizontal = 14.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    Icons.Default.CloudOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                                Text(
                                    "Offline mode: Editing, local compilation, USB upload & installed packages work offline. Internet is only needed for downloading packages/indexes.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            }
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            NavHost(
                                navController = navController,
                                startDestination = ProjectsRoute,
                            ) {
                                composable<ProjectsRoute> {
                                    ProjectsScreen(
                                        projects = projects,
                                        activeProject = activeProject,
                                        boards = visibleBoards,
                                        storageSummary = storageSummary,
                                        onOpenProject = viewModel::openProject,
                                        onCreateProject = viewModel::createProject,
                                        onRenameProject = viewModel::renameProject,
                                        onDuplicateProject = viewModel::duplicateProject,
                                        onDeleteProject = viewModel::deleteProject,
                                        onDeleteProjects = viewModel::deleteProjects,
                                        onImportZip = viewModel::importProjectFromZip,
                                        zipName = viewModel::displayName,
                                        onExportZip = viewModel::exportActiveProject,
                                        onNavigateToEditor = { navigateTo(EditorRoute) },
                                        enabledExtensions = settings.enabledExtensions,
                                    )
                                }
                                composable<EditorRoute> {
                                    EditorScreen(
                                        project = activeProject,
                                        files = projectFiles,
                                        openTabs = openTabs,
                                        activeTabPath = activeTabPath,
                                        boards = visibleBoards,
                                        usbDevices = usbDevices,
                                        selectedUsbDeviceId = selectedUsbDeviceId,
                                        settings = settings,
                                        isBuilding = isBuilding,
                                        isUploading = isUploading,
                                        uploadProgress = uploadProgress,
                                        liveBuildLog = liveBuildLog,
                                        onClearOutput = viewModel::clearBuildOutput,
                                        lastBuildResult = lastBuildResult,
                                        exportItems = remember(lastBuildResult, activeProject) { viewModel.computeExportItems() },
                                        onExport = { item, uri -> viewModel.exportBinaryTo(item, uri) },
                                        focusMode = focusMode,
                                        onToggleFocus = { focusMode = !focusMode },
                                        exampleGroups = exampleGroups,
                                        onOpenExamples = viewModel::openExamples,
                                        onDismissExamples = viewModel::dismissExamples,
                                        onPickExample = viewModel::openExample,
                                        onUploadBinary = viewModel::uploadBinaryFile,
                                        onRebuild = { viewModel.startBuild(ignoreCache = true) },
                                        onClearBuildCache = viewModel::clearBuildCache,
                                        outputFolderLabel = outputFolderLabel,
                                        onSetOutputFolder = viewModel::setOutputFolder,
                                        onSaveSketchToFolder = viewModel::saveSketchToOutputFolder,
                                        onExportLibraries = viewModel::exportLibrariesToOutputFolder,
                                        onOpenTab = viewModel::openFileTab,
                                        onCloseTab = viewModel::closeFileTab,
                                        onUpdateCode = viewModel::updateActiveTabContent,
                                        onUndo = viewModel::undoActiveTab,
                                        onRedo = viewModel::redoActiveTab,
                                        onSaveAll = viewModel::saveAllOpenTabs,
                                        onCreateFileOrFolder = viewModel::createFileOrFolder,
                                        onDeleteFile = viewModel::deleteProjectFile,
                                        onSelectBoard = viewModel::selectProjectBoard,
                                        onCompile = { viewModel.startBuild() },
                                        onStopBuild = viewModel::stopBuild,
                                        onUpload = viewModel::uploadLastBuild,
                                        onToggleFold = viewModel::toggleFoldLine,
                                        boardOptions = boardOptions,
                                        onOpenBoardOptions = viewModel::openBoardOptions,
                                        onDismissBoardOptions = viewModel::dismissBoardOptions,
                                        onSaveBoardOptions = viewModel::saveBoardOptions,
                                        uploadUi = uploadUi,
                                        onDismissUpload = viewModel::dismissUploadDialog,
                                        onRefreshUsb = viewModel::refreshUsbDevices,
                                        onSelectUsb = viewModel::selectUsbDevice,
                                        onRequestUsbPermission = viewModel::requestUsbPermission,
                                    )
                                }
                                composable<BoardsRoute> {
                                    BoardsScreen(
                                        packages = boardPackages,
                                        boards = visibleBoards,
                                        esp32MissingChipLibs = esp32MissingChipLibs,
                                        activeBoardId = activeProject?.targetBoardId,
                                        isOnline = isOnline,
                                        taskProgress = packageTaskProgress,
                                        taskStatus = packageTaskStatus,
                                        onRefreshIndexes = viewModel::syncBoardIndexes,
                                        onInstallPackage = viewModel::installBoardPackage,
                                        onInstallMissingEsp32Libs = viewModel::installMissingEsp32SdkLibs,
                                        onRemovePackage = viewModel::removeBoardPackage,
                                        onSelectBoard = { board ->
                                            viewModel.selectProjectBoard(board)
                                            navigateTo(EditorRoute)
                                        },
                                    )
                                }
                                composable<LibrariesRoute> {
                                    LibrariesScreen(
                                        onAddZip = viewModel::addLibraryZip,
                                        installedLibraries = installedLibraries,
                                        arduinoSearchResults = arduinoLibs,
                                        gitHubResults = gitHubLibs,
                                        indexCached = libraryIndexCached,
                                        targetArchitecture = activeBoardArch,
                                        isOnline = isOnline,
                                        taskStatus = packageTaskStatus,
                                        onSyncIndex = viewModel::syncLibraryIndex,
                                        onSearchArduino = viewModel::searchLibraries,
                                        onSearchGitHub = viewModel::searchGitHubLibraries,
                                        onInstallLibrary = viewModel::installLibrary,
                                        onRemoveLibrary = viewModel::removeLibrary,
                                        onImportFromFolder = viewModel::importLibrariesFromOutputFolder,
                                        conflicts = libraryConflicts,
                                        onShowExamples = viewModel::openLibraryExamples,
                                    )
                                    val libraryExamples by viewModel.libraryExamples.collectAsStateWithLifecycle()
                                    libraryExamples?.let { (_, groups) ->
                                        com.example.ardroid.ui.screens.ExamplesDialog(
                                            groups = groups,
                                            onPick = { if (viewModel.openLibraryExample(it)) navigateTo(EditorRoute) },
                                            onDismiss = viewModel::dismissLibraryExamples,
                                        )
                                    }
                                }
                                composable<ToolchainsRoute> {
                                    ToolchainsScreen(
                                        toolchains = toolchains,
                                        capabilityReport = capabilityReport,
                                        api36PocReport = api36PocReport,
                                        isRunningPoc = isRunningPoc,
                                        isOnline = isOnline,
                                        taskProgress = packageTaskProgress,
                                        taskStatus = packageTaskStatus,
                                        onReProbe = viewModel::reProbeToolchains,
                                        onRunApi36Poc = viewModel::runApi36ExecutionPoc,
                                        onInstallToolchain = viewModel::installToolchain,
                                        onRemoveToolchain = viewModel::removeToolchain,
                                    )
                                }
                                composable<SerialRoute> {
                                    androidx.compose.foundation.layout.Column {
                                        val ctx = androidx.compose.ui.platform.LocalContext.current
                                        androidx.compose.material3.TextButton(onClick = { com.example.openToolWindow(ctx, "serial") }) { androidx.compose.material3.Text("Open in new window") }
                                        SerialMonitorScreen(
                                            usbDevices = usbDevices,
                                            selectedDeviceId = selectedUsbDeviceId,
                                            isConnected = serialConnected,
                                            isPaused = serialPaused,
                                            statusMessage = serialStatus,
                                            messages = serialMessages,
                                            settings = settings,
                                            onRefreshDevices = viewModel::refreshUsbDevices,
                                            onSelectDevice = viewModel::selectUsbDevice,
                                            onRequestPermission = viewModel::requestUsbPermission,
                                            onConnect = viewModel::connectSerial,
                                            onDisconnect = viewModel::disconnectSerial,
                                            onTogglePause = viewModel.serialMonitor::togglePause,
                                            onClear = viewModel.serialMonitor::clearOutput,
                                            onSendText = viewModel::sendSerialText,
                                            logText = viewModel.serialMonitor::logText,
                                            onEnding = { viewModel.serialMonitor.lineEnding = it },
                                            onSetBaudRate = { baud ->
                                                scope.launch { viewModel.settingsRepo.setSerialBaudRate(baud) }
                                                viewModel.serialMonitor.setBaudRate(baud)
                                            },
                                            onToggleTimestamps = { v -> scope.launch { viewModel.settingsRepo.setSerialShowTimestamps(v) } },
                                            onToggleAutoScroll = { v -> scope.launch { viewModel.settingsRepo.setSerialAutoScroll(v) } },
                                            onToggleNewline = { v -> scope.launch { viewModel.settingsRepo.setSerialSendNewline(v) } },
                                            projectName = activeProject?.name,
                                        )
                                    }
                                }
                                composable<ExtensionsRoute> {
                                    ExtensionsScreen(
                                        enabledIds = settings.enabledExtensions,
                                        testOutput = extensionTestOutput,
                                        testRunning = extensionTestRunning,
                                        onSetEnabled = viewModel::setExtensionEnabled,
                                        onRunTest = viewModel::runExtensionTest,
                                        onOpenStm8Tools = { navigateTo(Stm8ToolsRoute) },
                                        onOpenStm8Debugger = { navigateTo(Stm8DebugRoute) },
                                        onOpenCh32vTools = { navigateTo(Ch32vToolsRoute) },
                                    )
                                }
                                composable<Stm8ToolsRoute> {
                                    androidx.compose.foundation.layout.Column {
                                        val ctx = androidx.compose.ui.platform.LocalContext.current
                                        androidx.compose.material3.TextButton(onClick = { com.example.openToolWindow(ctx, "stm8") }) { androidx.compose.material3.Text("Open in new window") }
                                        Stm8ToolsScreen(controller = viewModel.stm8Tools)
                                    }
                                }
                                composable<Ch32vToolsRoute> {
                                    androidx.compose.foundation.layout.Column {
                                        val ctx = androidx.compose.ui.platform.LocalContext.current
                                        androidx.compose.material3.TextButton(onClick = { com.example.openToolWindow(ctx, "ch32v") }) { androidx.compose.material3.Text("Open in new window") }
                                        Ch32vToolsScreen(controller = viewModel.ch32vTools)
                                    }
                                }
                                composable<Stm8DebugRoute> {
                                    Stm8DebugScreen(controller = viewModel.stm8Debug)
                                }
                                composable<SettingsRoute> {
                                    SettingsScreen(
                                        settings = settings,
                                        storageSummary = storageSummary,
                                        onSetDarkTheme = { v -> scope.launch { viewModel.settingsRepo.setDarkTheme(v) } },
                                        onSetEditorFontSize = { v -> scope.launch { viewModel.settingsRepo.setEditorFontSize(v) } },
                                        onSetUiScale = { v -> scope.launch { viewModel.settingsRepo.setUiScalePercent(v) } },
                                        onSetSerialFontSize = { v -> scope.launch { viewModel.settingsRepo.setSerialFontSize(v) } },
                                        onSetTabSize = { v -> scope.launch { viewModel.settingsRepo.setTabSize(v) } },
                                        onSetLineNumbers = { v -> scope.launch { viewModel.settingsRepo.setShowLineNumbers(v) } },
                                        onSetAutoSave = { v -> scope.launch { viewModel.settingsRepo.setAutoSave(v) } },
                                        onSetAutoIndent = { v -> scope.launch { viewModel.settingsRepo.setAutoIndent(v) } },
                                        onSetShowCompileStages = { v -> scope.launch { viewModel.settingsRepo.setShowCompileStages(v) } },
                                        onSetAvrUploadBaud = { v -> scope.launch { viewModel.settingsRepo.setAvrUploadBaud(v) } },
                                        onSetCustomToolchainDir = { path ->
                                            scope.launch {
                                                viewModel.settingsRepo.setCustomToolchainDir(path)
                                                viewModel.reProbeToolchains()
                                            }
                                        },
                                        onClearBuildArtifacts = viewModel::clearBuildArtifacts,
                                        onClearTempCache = viewModel::clearTempCache,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            }
        }
    }
    } // CompositionLocalProvider (UI zoom)
}
