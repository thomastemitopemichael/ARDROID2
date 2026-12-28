package com.example.ardroid.ui

import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import com.example.ardroid.stm8.Stm8Device
import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ardroid.boardmanager.BoardOptions
import com.example.ardroid.boardmanager.BoardOptionsState
import com.example.ardroid.boardmanager.BoardOptionsStore
import com.example.ardroid.boardmanager.BoardRepository
import com.example.ardroid.boardmanager.BoardsTxtParser
import com.example.ardroid.compiler.CompilerEngine
import com.example.ardroid.core.model.BoardPackageInfo
import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.BuildResult
import com.example.ardroid.core.model.LibraryInfo
import com.example.ardroid.core.model.PlatformFamily
import com.example.ardroid.core.model.ProjectBuildSystem
import com.example.ardroid.core.model.ProjectFileItem
import com.example.ardroid.core.model.SerialMessage
import com.example.ardroid.core.model.StorageSummary
import com.example.ardroid.core.model.ToolchainInfo
import com.example.ardroid.core.model.UsbDeviceEntry
import com.example.ardroid.editor.CodeEditorEngine
import com.example.ardroid.editor.EditorTab
import com.example.ardroid.extensions.ExtensionTestKind
import com.example.ardroid.extensions.ExtensionTests
import com.example.ardroid.librarymanager.LibraryRepository
import com.example.ardroid.project.ProjectManager
import com.example.ardroid.serialmonitor.SerialMonitorManager
import com.example.ardroid.storage.ArdroidDatabase
import com.example.ardroid.storage.IdeSettings
import com.example.ardroid.storage.InstalledLibraryEntity
import com.example.ardroid.storage.ProjectEntity
import com.example.ardroid.storage.SettingsRepository
import com.example.ardroid.storage.WorkspaceStorageManager
import com.example.ardroid.toolchain.Api36ExecutionPocReport
import com.example.ardroid.toolchain.EnvironmentCapabilityReport
import com.example.ardroid.toolchain.ToolchainManager
import com.example.ardroid.uploader.FirmwareUploader
import com.example.ardroid.uploader.UploadUiState
import com.example.ardroid.uploader.UploadResult
import com.example.ardroid.usb.UsbSerialManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ArdroidViewModel(application: Application) : AndroidViewModel(application) {

    private val db = ArdroidDatabase.getInstance(application)
    val storage = WorkspaceStorageManager(application)
    val settingsRepo = SettingsRepository(application)
    val projectManager = ProjectManager(db.projectDao(), storage)
    val boardRepo = BoardRepository(db.installedPackageDao(), storage)
    val libraryRepo = LibraryRepository(db.installedLibraryDao(), storage)
    val toolchainManager = ToolchainManager(application, db.installedToolchainDao(), storage)
    val compilerEngine = CompilerEngine(
        storage = storage,
        boardRepository = boardRepo,
        libraryRepository = libraryRepo,
        installedLibraryDao = db.installedLibraryDao(),
        toolchainManager = toolchainManager,
        buildRecordDao = db.buildRecordDao(),
    )
    val usbManager = UsbSerialManager(application)
    val uploader = FirmwareUploader(application, usbManager)
    val serialMonitor = SerialMonitorManager(usbManager).also {
        it.logFile = java.io.File(application.getExternalFilesDir(null) ?: application.filesDir, "serial.log")
    }

    private val uiCache = application.getSharedPreferences("ui_cache", 0)
    // Open tabs are remembered per project, so they survive switching projects and app restarts.
    private val editorSession = application.getSharedPreferences("editor_session", 0)
    private var openJob: kotlinx.coroutines.Job? = null
    val settings: StateFlow<IdeSettings> = settingsRepo.settingsFlow
        .onEach { uiCache.edit().putInt("scale", it.uiScalePercent).apply() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), IdeSettings(uiScalePercent = uiCache.getInt("scale", 100)))

    val projects: StateFlow<List<ProjectEntity>> = projectManager.projectsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val installedLibraries: StateFlow<List<InstalledLibraryEntity>> = libraryRepo.installedLibrariesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val boardPackages: StateFlow<List<BoardPackageInfo>> = boardRepo.packagesFlow
    val boards: StateFlow<List<BoardSpec>> = boardRepo.boardsFlow
    val esp32MissingChipLibs: StateFlow<List<String>> = boardRepo.esp32MissingChipLibsFlow
    val librarySearchResults: StateFlow<List<LibraryInfo>> = libraryRepo.searchResultsFlow
    val gitHubResults: StateFlow<List<LibraryInfo>> = libraryRepo.gitHubResultsFlow
    val libraryIndexCached: StateFlow<Boolean> = libraryRepo.indexCachedFlow
    val toolchains: StateFlow<List<ToolchainInfo>> = toolchainManager.toolchainsFlow
    val capabilityReport: StateFlow<EnvironmentCapabilityReport?> = toolchainManager.capabilityReportFlow
    val usbDevices: StateFlow<List<UsbDeviceEntry>> = usbManager.devicesFlow
    val selectedUsbDeviceId: StateFlow<Int?> = usbManager.selectedDeviceIdFlow
    val serialMessages: StateFlow<List<SerialMessage>> = serialMonitor.messagesFlow
    val serialConnected: StateFlow<Boolean> = serialMonitor.connectedFlow
    val serialPaused: StateFlow<Boolean> = serialMonitor.pausedFlow
    val serialStatus: StateFlow<String?> = serialMonitor.statusMessageFlow

    private val _isOnline = MutableStateFlow(storage.isOnline())
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _activeProject = MutableStateFlow<ProjectEntity?>(null)
    val activeProject: StateFlow<ProjectEntity?> = _activeProject.asStateFlow()

    private val _projectFiles = MutableStateFlow<List<ProjectFileItem>>(emptyList())
    val projectFiles: StateFlow<List<ProjectFileItem>> = _projectFiles.asStateFlow()

    private val _openTabs = MutableStateFlow<List<EditorTab>>(emptyList())
    val openTabs: StateFlow<List<EditorTab>> = _openTabs.asStateFlow()

    private val _activeTabPath = MutableStateFlow<String?>(null)
    val activeTabPath: StateFlow<String?> = _activeTabPath.asStateFlow()

    private val _isBuilding = MutableStateFlow(false)
    val isBuilding: StateFlow<Boolean> = _isBuilding.asStateFlow()

    private val _liveBuildLog = MutableStateFlow("")
    val liveBuildLog: StateFlow<String> = _liveBuildLog.asStateFlow()

    private val _lastBuildResult = MutableStateFlow<BuildResult?>(null)
    val lastBuildResult: StateFlow<BuildResult?> = _lastBuildResult.asStateFlow()

    private val _isUploading = MutableStateFlow(false)
    val isUploading: StateFlow<Boolean> = _isUploading.asStateFlow()

    private val _uploadProgress = MutableStateFlow(0f)
    val uploadProgress: StateFlow<Float> = _uploadProgress.asStateFlow()

    private val _lastUploadResult = MutableStateFlow<UploadResult?>(null)
    val lastUploadResult: StateFlow<UploadResult?> = _lastUploadResult.asStateFlow()

    private val _packageTaskStatus = MutableStateFlow<String?>(null)
    val packageTaskStatus: StateFlow<String?> = _packageTaskStatus.asStateFlow()

    private val _packageTaskProgress = MutableStateFlow<Float?>(null)
    val packageTaskProgress: StateFlow<Float?> = _packageTaskProgress.asStateFlow()

    private val _storageSummary = MutableStateFlow<StorageSummary?>(null)
    val storageSummary: StateFlow<StorageSummary?> = _storageSummary.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _api36PocReport = MutableStateFlow<Api36ExecutionPocReport?>(null)
    val api36PocReport: StateFlow<Api36ExecutionPocReport?> = _api36PocReport.asStateFlow()

    private val _isRunningPoc = MutableStateFlow(false)
    val isRunningPoc: StateFlow<Boolean> = _isRunningPoc.asStateFlow()

    private var buildJob: Job? = null

    // --- Extensions ---

    private val extensionTests = ExtensionTests(application, toolchainManager, usbManager)
    private val _extensionTestOutput = MutableStateFlow("")
    val extensionTestOutput: StateFlow<String> = _extensionTestOutput.asStateFlow()
    private val _extensionTestRunning = MutableStateFlow(false)
    val extensionTestRunning: StateFlow<Boolean> = _extensionTestRunning.asStateFlow()

    /** STM8 hex / memory tools; reads the open project's last build (hex and the .map next to it). */
    val stm8Tools = Stm8ToolsController(application, viewModelScope, usbManager) {
        val proj = _activeProject.value
        val board = proj?.let { boardRepo.getBoardById(it.targetBoardId) }
        val hex = _lastBuildResult.value?.takeIf { it.success }?.artifacts?.firstOrNull { it.format.equals("IHEX", ignoreCase = true) }?.absolutePath
        val device = board?.takeIf { it.family == PlatformFamily.STM8 }?.let { Stm8Device.forMcu(it.mcu) }
        Stm8BuildInfo(device, proj?.name ?: "", hex, hex?.let { it.substringBeforeLast('.') + ".map" })
    }

    /** CH32V tools through minichlink (WCH-LinkE): flash, read, erase, reboot, printf terminal. */
    val ch32vTools = Ch32vToolsController(
        application, viewModelScope, usbManager,
        lastBin = {
            _lastBuildResult.value?.takeIf { it.success }?.artifacts?.firstOrNull { it.format.equals("BIN", ignoreCase = true) }?.absolutePath
        },
        flashSizeBytes = {
            (boards.value.firstOrNull { it.id == _activeProject.value?.targetBoardId }?.flashKb ?: 16) * 1024
        },
    )

    /** STM8 debugger (halt, run, step, registers, memory, two hardware breakpoints). */
    val stm8Debug = Stm8DebugController(viewModelScope, usbManager) {
        val hex = _lastBuildResult.value?.takeIf { it.success }?.artifacts?.firstOrNull { it.format.equals("IHEX", ignoreCase = true) }?.absolutePath
        hex?.let { it.substringBeforeLast('.') + ".map" }
    }

    fun setExtensionEnabled(id: String, enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setExtensionEnabled(id, enabled) }
    }

    fun runExtensionTest(kind: ExtensionTestKind) {
        if (_extensionTestRunning.value) return
        _extensionTestRunning.value = true
        _extensionTestOutput.value = "Running ${kind.name}..."
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) { extensionTests.run(kind) }
            _extensionTestOutput.value = report
            _extensionTestRunning.value = false
        }
    }

    init {
        usbManager.register()
        viewModelScope.launch {
            projectManager.ensureStarterProjectsIfEmpty()
            val allProjects = projectManager.projectsFlow.first()
            val lastId = settingsRepo.settingsFlow.first().lastProjectId
            // Skip if the user has already opened something.
            if (_activeProject.value == null) {
                (allProjects.firstOrNull { it.id == lastId } ?: allProjects.firstOrNull())?.let { openProject(it) }
            }
            boardRepo.loadCachedIndexesAndInstalledBoards()
            libraryRepo.initialize()
            val curSettings = settingsRepo.settingsFlow.first()
            toolchainManager.refreshToolchainInventory(
                boardRepo.indexToolchainsFlow.value,
                curSettings.customToolchainDir,
                curSettings.verifiedToolchains,
            )
            refreshStorageSummary()
        }
    }

    override fun onCleared() {
        super.onCleared()
        serialMonitor.disconnect()
        usbManager.unregister()
    }

    fun refreshConnectivity() {
        _isOnline.value = storage.isOnline()
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun notifyMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun refreshStorageSummary() {
        viewModelScope.launch {
            _storageSummary.value = storage.computeStorageSummary()
        }
    }

    // --- Project Management ---

    private fun rememberTabs() {
        val id = _activeProject.value?.id ?: return
        editorSession.edit()
            .putString("tabs_$id", _openTabs.value.joinToString("\n") { it.relativePath })
            .putString("active_$id", _activeTabPath.value)
            .apply()
    }

    fun openProject(project: ProjectEntity) {
        val previous = _activeProject.value
        // Opening the project that is already open must not touch its tabs.
        if (previous?.id == project.id) {
            viewModelScope.launch {
                settingsRepo.setLastProjectId(project.id)
                _projectFiles.value = projectManager.listProjectFiles(project)
            }
            return
        }
        // Don't lose unsaved edits of the project being left.
        val unsaved = _openTabs.value.filter { it.isDirty }
        if (previous != null && unsaved.isNotEmpty()) {
            viewModelScope.launch { unsaved.forEach { projectManager.writeFile(previous, it.relativePath, it.content) } }
        }
        openJob?.cancel()
        _openTabs.value = emptyList()
        _activeTabPath.value = null
        _activeProject.value = project
        openJob = viewModelScope.launch {
            settingsRepo.setLastProjectId(project.id)
            val files = projectManager.listProjectFiles(project)
            _projectFiles.value = files
            val present = files.filter { !it.isDirectory }.map { it.relativePath }
            val saved = editorSession.getString("tabs_${project.id}", null)?.split('\n')?.filter { it in present }.orEmpty()
            val paths = saved.ifEmpty {
                listOfNotNull(present.firstOrNull { it == project.activeFileRelativePath } ?: present.firstOrNull())
            }
            val active = editorSession.getString("active_${project.id}", null)?.takeIf { it in paths } ?: paths.firstOrNull()
            val tabs = paths.map { loadTab(project, it) }
            // Keep anything the user opened while these were loading.
            _openTabs.value = tabs + _openTabs.value.filter { open -> open.relativePath !in paths }
            if (_activeTabPath.value == null) _activeTabPath.value = active
            rememberTabs()
        }
    }

    private suspend fun loadTab(proj: ProjectEntity, relativePath: String): EditorTab {
        val text = projectManager.readFile(proj, relativePath)
        val savedFolds = runCatching {
            settingsRepo.loadFolds(SettingsRepository.foldKey(proj.id, relativePath))
        }.getOrDefault(emptySet())
        return EditorTab(
            relativePath = relativePath,
            fileName = relativePath.substringAfterLast('/'),
            content = text,
            isDirty = false,
            collapsedFoldStartLines = savedFolds,
        )
    }

    fun createProject(
        name: String,
        family: PlatformFamily,
        buildSystem: ProjectBuildSystem,
        boardId: String,
    ) {
        viewModelScope.launch {
            val created = projectManager.createProject(name, family, buildSystem, boardId)
            openProject(created)
            refreshStorageSummary()
            _snackbarMessage.value = "Created ${created.name}"
        }
    }

    fun renameProject(project: ProjectEntity, newName: String) {
        viewModelScope.launch {
            val updated = projectManager.renameProject(project, newName)
            if (_activeProject.value?.id == project.id) _activeProject.value = updated
            _snackbarMessage.value = "Renamed to ${updated.name}"
        }
    }

    fun duplicateProject(project: ProjectEntity) {
        viewModelScope.launch {
            val copy = projectManager.duplicateProject(project)
            openProject(copy)
            refreshStorageSummary()
            _snackbarMessage.value = "Duplicated as ${copy.name}"
        }
    }

    fun deleteProject(project: ProjectEntity) = deleteProjects(listOf(project))

    fun deleteProjects(targets: List<ProjectEntity>) {
        if (targets.isEmpty()) return
        viewModelScope.launch {
            val deletingOpen = targets.any { it.id == _activeProject.value?.id }
            if (deletingOpen) {
                openJob?.cancel()
                _activeProject.value = null
                _projectFiles.value = emptyList()
                _openTabs.value = emptyList()
                _activeTabPath.value = null
            }
            targets.forEach {
                projectManager.deleteProject(it)
                editorSession.edit().remove("tabs_${it.id}").remove("active_${it.id}").apply()
            }
            if (deletingOpen) projectManager.projectsFlow.first().firstOrNull()?.let { openProject(it) }
            refreshStorageSummary()
            _snackbarMessage.value = "Deleted " + (targets.singleOrNull()?.name ?: "${targets.size} projects")
        }
    }

    // --- Board options (PSRAM, flash size, partition scheme, CPU frequency, ...) ---

    private val _boardOptions = MutableStateFlow<BoardOptionsState?>(null)
    val boardOptions: StateFlow<BoardOptionsState?> = _boardOptions.asStateFlow()

    /** Opens the options dialog for the active project's board, built from the installed core's boards.txt. */
    fun openBoardOptions() {
        val proj = _activeProject.value ?: return
        val board = boardRepo.getBoardById(proj.targetBoardId) ?: return
        viewModelScope.launch {
            val state = withContext(Dispatchers.IO) {
                val boardsTxt = boardRepo.findInstalledPlatformTxt(board.packageId)
                    ?.parentFile?.let { File(it, "boards.txt") }?.takeIf { it.isFile }
                    ?: return@withContext null
                val kv = BoardsTxtParser.parseKeyValueFile(boardsTxt.readText())
                val menus = BoardOptions.parseMenus(kv, board.id.substringAfterLast(':'))
                if (menus.isEmpty()) {
                    null
                } else {
                    val saved = BoardOptionsStore.load(File(proj.rootPath), board.id)
                    BoardOptionsState(board.name, menus, BoardOptions.resolveSelections(menus, saved))
                }
            }
            if (state == null) {
                _snackbarMessage.value = "No configurable options for ${board.name} (install its board package first)"
            } else {
                _boardOptions.value = state
            }
        }
    }

    fun dismissBoardOptions() {
        _boardOptions.value = null
    }

    fun saveBoardOptions(selections: Map<String, String>) {
        val proj = _activeProject.value ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                BoardOptionsStore.save(File(proj.rootPath), proj.targetBoardId, selections)
            }
            _boardOptions.value = null
            _snackbarMessage.value = "Board options saved"
        }
    }

    /** Upload baud rate chosen in the board options (e.g. "Upload Speed: 921600"), if any. */
    private fun boardWithChosenUploadSpeed(proj: ProjectEntity, board: BoardSpec): BoardSpec {
        return runCatching {
            val boardKey = board.id.substringAfterLast(':')
            val saved = BoardOptionsStore.load(File(proj.rootPath), board.id)
            if (saved.isEmpty()) return board
            val boardsTxt = boardRepo.findInstalledPlatformTxt(board.packageId)
                ?.parentFile?.let { File(it, "boards.txt") }?.takeIf { it.isFile } ?: return board
            val kv = BoardOptions.effectiveKv(
                BoardsTxtParser.parseKeyValueFile(boardsTxt.readText()),
                boardKey,
                saved,
            )
            val speed = kv["$boardKey.upload.speed"]?.trim()?.toIntOrNull()
            if (speed != null && speed > 0) board.copy(uploadSpeed = speed) else board
        }.getOrDefault(board)
    }

    fun selectProjectBoard(board: BoardSpec) {
        val proj = _activeProject.value ?: return
        if (_isBuilding.value || _isUploading.value) {
            _snackbarMessage.value = "Wait for the build or upload to finish before changing the board"
            return
        }
        viewModelScope.launch {
            val updated = projectManager.updateTargetBoard(proj, board.id, board.family)
            _activeProject.value = updated
            // Firmware built for the previous board must never be uploaded to the new one.
            if (proj.targetBoardId != board.id) _lastBuildResult.value = null
            val warning = withContext(Dispatchers.IO) { projectManager.missingSourceWarning(updated) }
            _snackbarMessage.value = "Target board: ${board.name}" + (warning?.let { ". $it" } ?: "")
        }
    }

    /** Binaries of the last successful build that can be exported (app .bin, merged image, ELF, HEX, UF2 ...). */
    fun computeExportItems(): List<com.example.ardroid.uploader.FirmwareExporter.ExportItem> {
        val proj = _activeProject.value ?: return emptyList()
        val result = _lastBuildResult.value ?: return emptyList()
        if (!result.success) return emptyList()
        return com.example.ardroid.uploader.FirmwareExporter.items(
            boardRepo.getBoardById(proj.targetBoardId), proj.name, result.artifacts,
        )
    }

    fun exportBinaryTo(item: com.example.ardroid.uploader.FirmwareExporter.ExportItem, uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { item.producer() }
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: error("Cannot open destination URI")
                bytes.size
            }.onSuccess {
                _snackbarMessage.value = "Exported ${item.fileName} ($it bytes)"
            }.onFailure {
                _snackbarMessage.value = "Export failed: ${it.message}"
            }
        }
    }

    fun exportActiveProject(uri: Uri) {
        val proj = _activeProject.value ?: return
        viewModelScope.launch {
            runCatching {
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                    projectManager.exportProjectZip(proj, out)
                } ?: error("Cannot open destination URI")
            }.onSuccess {
                _snackbarMessage.value = "Exported ${proj.name}.zip"
            }.onFailure {
                _snackbarMessage.value = "Export failed: ${it.message}"
            }
        }
    }

    fun importProjectFromZip(name: String, uri: Uri, boardId: String?) {
        viewModelScope.launch {
            runCatching {
                getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                    projectManager.importProjectZip(name, input, boardId)
                } ?: error("Cannot open source ZIP")
            }.onSuccess { imported ->
                openProject(imported)
                refreshStorageSummary()
                val boardName = boardRepo.getBoardById(imported.targetBoardId)?.name ?: imported.targetBoardId
                _snackbarMessage.value = "Imported ${imported.name} for $boardName"
            }.onFailure {
                _snackbarMessage.value = "Import failed: ${it.message}"
            }
        }
    }

    /** Installed library name -> other installed libraries that provide the same header. */
    val libraryConflicts: StateFlow<Map<String, List<String>>> = libraryRepo.installedLibrariesFlow
        .map { libs -> com.example.ardroid.librarymanager.LibraryConflicts.find(libs.map { it.name to java.io.File(it.installPath) }) }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    // --- Editor & File Operations ---

    fun openFileTab(relativePath: String) {
        val proj = _activeProject.value ?: return
        if (_openTabs.value.any { it.relativePath == relativePath }) {
            _activeTabPath.value = relativePath
            rememberTabs()
            return
        }
        viewModelScope.launch {
            val tab = loadTab(proj, relativePath)
            // The project may have changed, or a second tap may have opened it, while reading.
            if (_activeProject.value?.id != proj.id) return@launch
            if (_openTabs.value.none { it.relativePath == relativePath }) _openTabs.value = _openTabs.value + tab
            _activeTabPath.value = relativePath
            rememberTabs()
        }
    }

    fun closeFileTab(relativePath: String) {
        val current = _openTabs.value
        val tab = current.firstOrNull { it.relativePath == relativePath }
        if (tab != null && tab.isDirty) {
            saveTab(tab)
        }
        val remaining = current.filterNot { it.relativePath == relativePath }
        _openTabs.value = remaining
        if (_activeTabPath.value == relativePath) {
            _activeTabPath.value = remaining.lastOrNull()?.relativePath
        }
        rememberTabs()
    }

    fun updateActiveTabContent(newContent: String, newCursorOffset: Int) {
        val activePath = _activeTabPath.value ?: return
        val tabs = _openTabs.value.toMutableList()
        val idx = tabs.indexOfFirst { it.relativePath == activePath }
        if (idx < 0) return
        val old = tabs[idx]
        if (old.content == newContent) {
            tabs[idx] = old.copy(cursorOffset = newCursorOffset)
            _openTabs.value = tabs
            return
        }

        val curSettings = settings.value
        var finalText = newContent
        var finalCursor = newCursorOffset
        if (curSettings.autoIndent) {
            CodeEditorEngine.applyAutoIndentOnNewline(old.content, newContent, newCursorOffset, curSettings.tabSize)?.let {
                finalText = it.first
                finalCursor = it.second
            }
        }

        val undo = (old.undoStack + old.content).takeLast(40)
        tabs[idx] = old.copy(
            content = finalText,
            isDirty = true,
            cursorOffset = finalCursor,
            undoStack = undo,
            redoStack = emptyList(),
        )
        _openTabs.value = tabs

        if (curSettings.autoSave) {
            saveTab(tabs[idx])
        }
    }

    fun undoActiveTab() {
        val activePath = _activeTabPath.value ?: return
        val tabs = _openTabs.value.toMutableList()
        val idx = tabs.indexOfFirst { it.relativePath == activePath }
        if (idx < 0) return
        val tab = tabs[idx]
        val prev = tab.undoStack.lastOrNull() ?: return
        tabs[idx] = tab.copy(
            content = prev,
            isDirty = true,
            undoStack = tab.undoStack.dropLast(1),
            redoStack = (tab.redoStack + tab.content).takeLast(40),
        )
        _openTabs.value = tabs
        if (settings.value.autoSave) saveTab(tabs[idx])
    }

    fun redoActiveTab() {
        val activePath = _activeTabPath.value ?: return
        val tabs = _openTabs.value.toMutableList()
        val idx = tabs.indexOfFirst { it.relativePath == activePath }
        if (idx < 0) return
        val tab = tabs[idx]
        val next = tab.redoStack.lastOrNull() ?: return
        tabs[idx] = tab.copy(
            content = next,
            isDirty = true,
            undoStack = (tab.undoStack + tab.content).takeLast(40),
            redoStack = tab.redoStack.dropLast(1),
        )
        _openTabs.value = tabs
        if (settings.value.autoSave) saveTab(tabs[idx])
    }

    fun toggleFoldLine(startLine: Int) {
        val activePath = _activeTabPath.value ?: return
        val tabs = _openTabs.value.toMutableList()
        val idx = tabs.indexOfFirst { it.relativePath == activePath }
        if (idx < 0) return
        val tab = tabs[idx]
        val nextFolds = if (startLine in tab.collapsedFoldStartLines) {
            tab.collapsedFoldStartLines - startLine
        } else {
            tab.collapsedFoldStartLines + startLine
        }
        tabs[idx] = tab.copy(collapsedFoldStartLines = nextFolds)
        _openTabs.value = tabs
        val proj = _activeProject.value ?: return
        viewModelScope.launch {
            runCatching { settingsRepo.saveFolds(SettingsRepository.foldKey(proj.id, tab.relativePath), nextFolds) }
        }
    }

    fun saveAllOpenTabs() {
        _openTabs.value.filter { it.isDirty }.forEach { saveTab(it) }
    }

    private fun saveTab(tab: EditorTab) {
        val proj = _activeProject.value ?: return
        viewModelScope.launch {
            projectManager.writeFile(proj, tab.relativePath, tab.content)
            _openTabs.value = _openTabs.value.map {
                if (it.relativePath == tab.relativePath) it.copy(isDirty = false) else it
            }
            _projectFiles.value = projectManager.listProjectFiles(proj)
        }
    }

    fun createFileOrFolder(relativePath: String, isDirectory: Boolean) {
        val proj = _activeProject.value ?: return
        viewModelScope.launch {
            val defaultContent = if (!isDirectory && relativePath.endsWith(".h") || relativePath.endsWith(".hpp")) {
                "#pragma once\n\n"
            } else ""
            projectManager.createFileOrFolder(proj, relativePath, isDirectory, defaultContent)
            _projectFiles.value = projectManager.listProjectFiles(proj)
            if (!isDirectory) openFileTab(relativePath.trimStart('/'))
        }
    }

    fun deleteProjectFile(relativePath: String) {
        val proj = _activeProject.value ?: return
        viewModelScope.launch {
            projectManager.deleteFile(proj, relativePath)
            _openTabs.value = _openTabs.value.filterNot { it.relativePath == relativePath }
            if (_activeTabPath.value == relativePath) {
                _activeTabPath.value = _openTabs.value.lastOrNull()?.relativePath
            }
            rememberTabs()
            _projectFiles.value = projectManager.listProjectFiles(proj)
        }
    }

    // --- Compilation & Upload ---

    private val buildCache = com.example.ardroid.compiler.BuildCache(storage)

    // --- Visible output folder (sketches, binaries, libraries) ---
    private val outputFolder = com.example.ardroid.storage.OutputFolder(getApplication())
    private val _outputFolderLabel = MutableStateFlow(outputFolder.label())
    val outputFolderLabel: StateFlow<String?> = _outputFolderLabel.asStateFlow()

    fun setOutputFolder(uri: Uri?) {
        outputFolder.setTree(uri)
        _outputFolderLabel.value = outputFolder.label()
        _snackbarMessage.value = when {
            uri == null -> "Output folder removed"
            !outputFolder.isSet() -> "Android did not grant access to that folder; choose another one"
            else -> "Output folder: ${outputFolder.label()}/ARDROID"
        }
    }

    /** Copies installed libraries to the output folder. A failure here must not fail the install itself. */
    private suspend fun mirrorLibraries(): Boolean {
        if (!outputFolder.isSet()) return true
        return withContext(Dispatchers.IO) { runCatching { outputFolder.saveLibraries(storage.librariesDir) }.isSuccess }
    }

    /** Copies the current sketch into the output folder. */
    fun saveSketchToOutputFolder() {
        val proj = _activeProject.value ?: return
        if (!outputFolder.isSet()) { _snackbarMessage.value = "Choose an output folder first (\u22EE menu)"; return }
        saveAllOpenTabs()
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    _openTabs.value.filter { it.isDirty }.forEach { projectManager.writeFile(proj, it.relativePath, it.content) }
                    outputFolder.saveSketch(proj.name, File(proj.rootPath))
                }
            }.onSuccess { _snackbarMessage.value = "Saved $it file(s) to ${outputFolder.label()}/ARDROID/Sketches/${proj.name}" }
                .onFailure { _snackbarMessage.value = "Save to output folder failed: ${it.message}" }
        }
    }

    fun addLibraryZip(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val app = getApplication<Application>()
                app.contentResolver.openInputStream(uri)!!.use { libraryRepo.installZip(displayName(uri), it) }
            }.onSuccess {
                val copied = mirrorLibraries()
                _snackbarMessage.value = "Added ${it.name}" + if (copied) "" else " (copy to output folder failed)"
            }
                .onFailure { _snackbarMessage.value = "Add ZIP failed: ${it.message}" }
        }
    }

    fun displayName(uri: Uri): String = getApplication<Application>().contentResolver
        .query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Imported.zip"

    fun importLibrariesFromOutputFolder() {
        if (!outputFolder.isSet()) { _snackbarMessage.value = "Choose an output folder first (\u22EE menu)"; return }
        if (importingLibraries) return
        importingLibraries = true
        viewModelScope.launch {
            runCatching { libraryRepo.importFromFolder(outputFolder) { _snackbarMessage.value = it } }
                .onSuccess { r ->
                    _snackbarMessage.value = buildString {
                        if (r.added.isEmpty() && r.skipped.isEmpty() && r.failed.isEmpty()) {
                            append("Nothing found in ${outputFolder.label()}/ARDROID/Libraries")
                        } else {
                            append("Imported ${r.added.size}, already installed ${r.skipped.size}")
                            if (r.failed.isNotEmpty()) append(", failed: ${r.failed.joinToString()}")
                        }
                    }
                    refreshStorageSummary()
                }
                .onFailure { _snackbarMessage.value = "Library import failed: ${it.message}" }
            importingLibraries = false
        }
    }

    private var importingLibraries = false

    fun exportLibrariesToOutputFolder() {
        if (!outputFolder.isSet()) { _snackbarMessage.value = "Choose an output folder first (\u22EE menu)"; return }
        viewModelScope.launch {
            _snackbarMessage.value = "Copying libraries ..."
            runCatching { withContext(Dispatchers.IO) { outputFolder.saveLibraries(storage.librariesDir) } }
                .onSuccess { n -> _snackbarMessage.value = "Copied $n librar${if (n == 1) "y" else "ies"} to ${outputFolder.label()}/ARDROID/Libraries" }
                .onFailure { _snackbarMessage.value = "Copying libraries failed: ${it.message}" }
        }
    }

    /** Removes every stored build so the next Compile starts from scratch. */
    fun clearBuildOutput() {
        _liveBuildLog.value = ""
        // Keep the result itself: export and flashing still need its binaries.
        _lastBuildResult.value = _lastBuildResult.value?.copy(diagnostics = emptyList())
    }

    fun clearBuildCache() {
        viewModelScope.launch {
            val freed = withContext(Dispatchers.IO) { buildCache.clear() }
            _snackbarMessage.value = "Build cache cleared (${freed / 1024} KB freed)"
        }
    }

    /** [ignoreCache] = true recompiles even if an identical build is stored. */
    fun startBuild(ignoreCache: Boolean = false) {
        val proj = _activeProject.value ?: return
        val board = boardRepo.getBoardById(proj.targetBoardId) ?: boards.value.firstOrNull() ?: return
        if (_isBuilding.value) return

        saveAllOpenTabs()
        _isBuilding.value = true
        _liveBuildLog.value = ""
        _lastBuildResult.value = null

        buildJob = viewModelScope.launch {
            val outDir = File(storage.buildsDir, proj.id)
            // Make sure the cache key sees exactly what the compiler will see.
            _openTabs.value.filter { it.isDirty }.forEach { projectManager.writeFile(proj, it.relativePath, it.content) }
            val key = withContext(Dispatchers.IO) {
                runCatching { buildCache.keyFor(proj, board, settings.value.customToolchainDir) }.getOrNull()
            }
            val hit = if (!ignoreCache && key != null) withContext(Dispatchers.IO) { buildCache.restore(key, outDir) } else null
            val result = if (hit != null) {
                _liveBuildLog.value += "[CACHE] Same code, board and options as a previous successful build: " +
                    "reused the stored binaries, nothing was recompiled. (Use Rebuild in the \u22EE menu to force a full compile.)\n"
                hit.result.copy(durationMs = 0L)
            } else {
                compilerEngine.compileProject(
                    project = proj,
                    board = board,
                    customToolchainDir = settings.value.customToolchainDir,
                ) { line ->
                    val shown = if (settings.value.showCompileStages) com.example.ardroid.compiler.BuildStages.translate(line) ?: line else line
                    _liveBuildLog.value = _liveBuildLog.value + shown + "\n"
                }
            }
            if (hit == null && key != null && result.success) {
                withContext(Dispatchers.IO) { buildCache.store(key, result, outDir) }
            }
            _lastBuildResult.value = result
            _isBuilding.value = false
            if (result.success && outputFolder.isSet()) {
                // Keep a copy of the binaries (and the sketch) in the folder the user can see.
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        outputFolder.saveSketch(proj.name, File(proj.rootPath))
                        outputFolder.saveBinaries(board, proj.name, result.artifacts)
                    }.getOrDefault(emptyList())
                }
                if (saved.isNotEmpty()) {
                    _liveBuildLog.value += "[OUTPUT] Saved to ${outputFolder.label()}/ARDROID/Binaries/${proj.name}: ${saved.joinToString()}\n"
                }
            }
            if (result.success && result.verifiedToolchainId != null && result.verifiedCompilationSummary != null) {
                settingsRepo.recordVerifiedToolchainCompilation(
                    result.verifiedToolchainId,
                    result.verifiedCompilationSummary,
                )
                result.verifiedDependencyIds.forEach { depId ->
                    settingsRepo.recordVerifiedToolchainCompilation(depId, result.verifiedCompilationSummary)
                }
            }
            val cur = settingsRepo.settingsFlow.first()
            toolchainManager.refreshToolchainInventory(
                boardRepo.indexToolchainsFlow.value,
                cur.customToolchainDir,
                cur.verifiedToolchains,
            )
            refreshStorageSummary()
        }
    }

    fun stopBuild() {
        compilerEngine.cancelCurrentBuild()
        buildJob?.cancel()
        _isBuilding.value = false
        _liveBuildLog.value += "\n[STOPPED] Compilation aborted.\n"
    }

    private val _uploadUi = MutableStateFlow<UploadUiState?>(null)
    val uploadUi: StateFlow<UploadUiState?> = _uploadUi.asStateFlow()

    fun dismissUploadDialog() {
        if (!_isUploading.value) _uploadUi.value = null
    }

    fun uploadLastBuild(picoMountTreeUri: Uri? = null) {
        val proj = _activeProject.value ?: return
        val baseBoard = boardRepo.getBoardById(proj.targetBoardId) ?: return
        val isPico = baseBoard.family == PlatformFamily.RP_PICO || baseBoard.family == PlatformFamily.RP_PICO2

        val artifacts = _lastBuildResult.value?.artifacts.orEmpty()
        // The result also lists partition table / bootloader / ELF; the thing to flash is the firmware image.
        val artifact = if (isPico) {
            artifacts.firstOrNull { it.isValid && it.format == "UF2" }
        } else {
            artifacts.firstOrNull { it.isValid && it.format in setOf("BIN", "IHEX", "UF2") }
        }
        if (artifact == null) {
            _snackbarMessage.value = "Nothing to upload yet. Tap Compile first and wait for it to succeed."
            return
        }
        performUpload(proj, baseBoard, artifact, artifacts, picoMountTreeUri, null)
    }

    /**
     * Flashes a precompiled file the user picked (.bin for ESP32 at [espOffset], .hex for AVR, .uf2 for Pico).
     * Nothing is compiled; the project's board decides how the file is written.
     */
    fun uploadBinaryFile(uri: Uri, espOffset: Int?, picoMountTreeUri: Uri? = null) {
        val proj = _activeProject.value ?: return
        val baseBoard = boardRepo.getBoardById(proj.targetBoardId) ?: return
        if (_isUploading.value) return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val picked = withContext(Dispatchers.IO) {
                runCatching {
                    var display = "firmware.bin"
                    ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0)?.let { display = it }
                    }
                    val safe = display.replace(Regex("[^A-Za-z0-9_.-]"), "_")
                    val dir = File(ctx.cacheDir, "upload_bin").apply { deleteRecursively(); mkdirs() }
                    val dest = File(dir, safe)
                    ctx.contentResolver.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } }
                        ?: error("Cannot open the selected file")
                    dest
                }
            }
            val file = picked.getOrElse {
                _snackbarMessage.value = "Could not read the file: ${it.message}"
                return@launch
            }
            val ext = file.extension.lowercase()
            val format = when (ext) {
                "hex", "ihx" -> "IHEX"
                "uf2" -> "UF2"
                else -> "BIN"
            }
            val expected = when (baseBoard.family) {
                PlatformFamily.ARDUINO_AVR -> "IHEX"
                PlatformFamily.ESP32 -> "BIN"
                PlatformFamily.RP_PICO, PlatformFamily.RP_PICO2 -> "UF2"
                PlatformFamily.STM8 -> "IHEX"
                PlatformFamily.CH32V -> "IHEX"
            }
            if (format != expected) {
                val want = when (expected) { "IHEX" -> ".hex"; "UF2" -> ".uf2"; else -> ".bin" }
                _snackbarMessage.value = "${baseBoard.name} needs a $want file, but ${file.name} is a .$ext file."
                return@launch
            }
            val artifact = com.example.ardroid.core.model.BuildArtifact(
                fileName = file.name,
                absolutePath = file.absolutePath,
                format = format,
                sizeBytes = file.length(),
                isValid = file.length() > 0,
                summary = "Precompiled file picked by the user",
            )
            performUpload(proj, baseBoard, artifact, listOf(artifact), picoMountTreeUri, espOffset)
        }
    }

    private fun performUpload(
        proj: ProjectEntity,
        baseBoard: BoardSpec,
        artifact: com.example.ardroid.core.model.BuildArtifact,
        artifacts: List<com.example.ardroid.core.model.BuildArtifact>,
        picoMountTreeUri: Uri?,
        espOffset: Int?,
    ) {
        val board = boardWithChosenUploadSpeed(proj, baseBoard)
        // Only a speed the user picked in the board options is used for flashing; otherwise the safe default.
        val flashBaud = board.uploadSpeed.takeIf { it != baseBoard.uploadSpeed }
        val isPico = board.family == PlatformFamily.RP_PICO || board.family == PlatformFamily.RP_PICO2
        if (_isUploading.value) return

        if (!isPico) {
            val dev = usbDevices.value.firstOrNull { it.deviceId == selectedUsbDeviceId.value }
            if (dev == null) {
                _snackbarMessage.value = "No USB board found. Connect it with a USB OTG cable, then tap the USB chip."
                return
            }
            if (!dev.hasPermission) {
                usbManager.requestPermission(dev.deviceId)
                _snackbarMessage.value = "Allow USB access in the Android prompt, then tap Upload again."
                return
            }
        }

        // The Serial Monitor would keep the port open and block the flasher.
        if (serialConnected.value) serialMonitor.disconnect()
        _isUploading.value = true
        _uploadProgress.value = 0f
        _uploadUi.value = UploadUiState(boardName = board.name, stage = "Starting upload...")

        viewModelScope.launch {
            val res = uploader.uploadFirmware(
                board = board,
                artifact = artifact,
                deviceId = selectedUsbDeviceId.value,
                picoMountTreeUri = picoMountTreeUri,
                allArtifacts = artifacts,
                flashBaud = flashBaud,
                espFlashOffset = espOffset,
                avrBaud = flashBaud ?: settings.value.avrUploadBaud.takeIf { it > 0 },
            ) { pct, msg ->
                _uploadProgress.value = pct
                _uploadUi.update { st ->
                    st?.copy(
                        progress = pct,
                        stage = msg.ifBlank { st.stage },
                        log = if (msg.isBlank()) st.log else (st.log + msg).takeLast(200),
                    )
                }
                if (msg.isNotBlank()) _liveBuildLog.value += "[UPLOAD] $msg\n"
            }
            _lastUploadResult.value = res
            _isUploading.value = false
            _uploadUi.update { st ->
                st?.copy(
                    finished = true,
                    success = res.success,
                    message = res.message,
                    progress = if (res.success) 1f else st.progress,
                )
            }
            _snackbarMessage.value = res.message
        }
    }

    // --- Examples ---

    private val exampleRepo = com.example.ardroid.examples.ExampleRepository(storage) {
        toolchainManager.bundledRiscvRoot()?.let { java.io.File(it, "share/ch32fun/examples") }
    }
    private val _exampleGroups = MutableStateFlow<List<com.example.ardroid.examples.ExampleGroup>?>(null)
    val exampleGroups: StateFlow<List<com.example.ardroid.examples.ExampleGroup>?> = _exampleGroups.asStateFlow()

    fun openExamples() {
        val proj = _activeProject.value
        val board = proj?.let { boardRepo.getBoardById(it.targetBoardId) }
        viewModelScope.launch {
            _exampleGroups.value = withContext(Dispatchers.IO) { exampleRepo.groupsFor(board) }
        }
    }

    fun dismissExamples() { _exampleGroups.value = null }

    // --- Examples of one library, opened from the Library Manager ---
    private val _libraryExamples =
        MutableStateFlow<Pair<InstalledLibraryEntity, List<com.example.ardroid.examples.ExampleGroup>>?>(null)
    val libraryExamples = _libraryExamples.asStateFlow()

    fun openLibraryExamples(library: InstalledLibraryEntity) {
        viewModelScope.launch {
            val groups = withContext(Dispatchers.IO) { exampleRepo.forLibrary(java.io.File(library.installPath)) }
            if (groups.isEmpty()) _snackbarMessage.value = "${library.name} has no examples"
            else _libraryExamples.value = library to groups
        }
    }

    fun dismissLibraryExamples() { _libraryExamples.value = null }

    /**
     * Opens a library example as a new project. Keeps the current board if the library supports it, otherwise
     * picks one that does (Uno first). Returns false if no Arduino board fits.
     */
    fun openLibraryExample(example: com.example.ardroid.examples.ExampleSketch): Boolean {
        val library = _libraryExamples.value?.first ?: return false
        _libraryExamples.value = null
        val archs = library.architectures.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        // Library examples are Arduino sketches, which the plain C (STM8, CH32V) projects can't build.
        fun fits(b: BoardSpec) = b.family != PlatformFamily.STM8 && b.family != PlatformFamily.CH32V &&
            (archs.isEmpty() || "*" in archs || b.architecture.lowercase() in archs)
        val current = _activeProject.value?.let { boardRepo.getBoardById(it.targetBoardId) }
        val board = current?.takeIf { fits(it) }
            ?: boards.value.firstOrNull { it.id == "arduino:avr:uno" && fits(it) }
            ?: boards.value.firstOrNull { fits(it) }
        if (board == null) {
            _snackbarMessage.value = "No installed board supports ${library.name} (${library.architectures})"
            return false
        }
        openExample(example, board)
        return true
    }

    /** Creates a new project for the active board that contains the example's files, and opens it. */
    fun openExample(example: com.example.ardroid.examples.ExampleSketch, onBoard: BoardSpec? = null) {
        val proj = _activeProject.value
        val board = onBoard ?: proj?.let { boardRepo.getBoardById(it.targetBoardId) } ?: boards.value.firstOrNull() ?: return
        _exampleGroups.value = null
        viewModelScope.launch {
            val files = withContext(Dispatchers.IO) { example.files() }
            if (files.isEmpty()) {
                _snackbarMessage.value = "This example has no files"
                return@launch
            }
            val created = projectManager.createProject(
                example.name, board.family,
                when (board.family) {
                    PlatformFamily.STM8 -> ProjectBuildSystem.SDCC_C
                    PlatformFamily.CH32V -> ProjectBuildSystem.CH32FUN_C
                    else -> ProjectBuildSystem.ARDUINO_SKETCH
                },
                board.id,
            )
            val mainRel = created.activeFileRelativePath
            val primary = if (board.family == PlatformFamily.CH32V) {
                // The C file with main() becomes the project's main.c; the example's funconfig.h replaces the default one.
                files.entries.firstOrNull { it.key.endsWith(".c") && Regex("""\bint\s+main\s*\(""").containsMatchIn(it.value) }?.key
                    ?: files.keys.firstOrNull { it.endsWith(".c") }
            } else {
                files.keys.firstOrNull { it.substringBeforeLast('.').substringAfterLast('/') == example.name && it.endsWith(".ino") }
                    ?: files.keys.firstOrNull { it.endsWith(".ino") || it.endsWith(".pde") }
            }
            files.forEach { (rel, text) ->
                val target = if (rel == primary) mainRel else if (rel.endsWith(".pde")) rel.removeSuffix(".pde") + ".ino" else rel
                projectManager.writeFile(created, target, text)
            }
            openProject(created)
            refreshStorageSummary()
            _snackbarMessage.value = "Opened example ${example.name}"
        }
    }

    // --- Board, Library, Toolchain Managers ---

    fun syncBoardIndexes() {
        refreshConnectivity()
        viewModelScope.launch {
            _packageTaskProgress.value = 0.1f
            val res = boardRepo.refreshRemoteIndexes { status ->
                _packageTaskStatus.value = status
            }
            _packageTaskProgress.value = null
            _packageTaskStatus.value = null
            val cur = settingsRepo.settingsFlow.first()
            toolchainManager.refreshToolchainInventory(
                boardRepo.indexToolchainsFlow.value,
                cur.customToolchainDir,
                cur.verifiedToolchains,
            )
            res.onSuccess { count ->
                _snackbarMessage.value = "Refreshed $count board package index(es)"
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "Index refresh failed"
            }
        }
    }

    fun installBoardPackage(pkg: BoardPackageInfo) {
        refreshConnectivity()
        viewModelScope.launch {
            val res = boardRepo.installOrUpdatePackage(pkg) { pct, msg ->
                _packageTaskProgress.value = pct
                _packageTaskStatus.value = msg
            }
            _packageTaskProgress.value = null
            _packageTaskStatus.value = null
            val cur = settingsRepo.settingsFlow.first()
            toolchainManager.refreshToolchainInventory(
                boardRepo.indexToolchainsFlow.value,
                cur.customToolchainDir,
                cur.verifiedToolchains,
            )
            refreshStorageSummary()
            res.onSuccess {
                _snackbarMessage.value = "Installed ${pkg.name} v${it.version}"
            }.onFailure {
                _snackbarMessage.value = it.message ?: "Install failed"
            }
        }
    }

    fun installMissingEsp32SdkLibs() {
        refreshConnectivity()
        viewModelScope.launch {
            val res = boardRepo.installMissingEsp32ChipLibs { pct, msg ->
                _packageTaskProgress.value = pct
                _packageTaskStatus.value = msg
            }
            _packageTaskProgress.value = null
            _packageTaskStatus.value = null
            val cur = settingsRepo.settingsFlow.first()
            toolchainManager.refreshToolchainInventory(
                boardRepo.indexToolchainsFlow.value,
                cur.customToolchainDir,
                cur.verifiedToolchains,
            )
            refreshStorageSummary()
            res.onSuccess { count ->
                _snackbarMessage.value = if (count > 0) {
                    "Installed $count ESP32 SDK library package(s)"
                } else {
                    "All ESP32 SDK libraries are already installed"
                }
            }.onFailure {
                _snackbarMessage.value = it.message ?: "ESP32 SDK libs install failed"
            }
        }
    }

    fun removeBoardPackage(packageId: String) {
        viewModelScope.launch {
            boardRepo.removePackage(packageId)
            if (packageId == "esp32:esp32") {
                settingsRepo.clearVerifiedToolchainCompilation("esp32:esp32s3-libs")
                settingsRepo.clearVerifiedToolchainCompilation("esp32:xtensa-esp32-elf-gcc")
            }
            val cur = settingsRepo.settingsFlow.first()
            toolchainManager.refreshToolchainInventory(
                boardRepo.indexToolchainsFlow.value,
                cur.customToolchainDir,
                cur.verifiedToolchains,
            )
            refreshStorageSummary()
            _snackbarMessage.value = "Removed package $packageId"
        }
    }

    fun syncLibraryIndex() {
        refreshConnectivity()
        viewModelScope.launch {
            _packageTaskProgress.value = 0.2f
            val res = libraryRepo.syncArduinoLibraryIndex { msg ->
                _packageTaskStatus.value = msg
            }
            _packageTaskProgress.value = null
            _packageTaskStatus.value = null
            res.onSuccess { count ->
                _snackbarMessage.value = "Indexed $count Arduino libraries offline"
            }.onFailure {
                _snackbarMessage.value = it.message ?: "Library index sync failed"
            }
        }
    }

    fun searchLibraries(query: String) {
        viewModelScope.launch {
            libraryRepo.searchLocalIndex(query)
        }
    }

    fun searchGitHubLibraries(query: String) {
        refreshConnectivity()
        viewModelScope.launch {
            _packageTaskStatus.value = "Searching GitHub..."
            val res = libraryRepo.searchGitHubRepositories(query)
            _packageTaskStatus.value = null
            res.onFailure {
                _snackbarMessage.value = it.message ?: "GitHub search failed"
            }
        }
    }

    fun installLibrary(lib: LibraryInfo) {
        refreshConnectivity()
        viewModelScope.launch {
            val res = libraryRepo.installLibrary(lib) { msg ->
                _packageTaskStatus.value = msg
            }
            _packageTaskStatus.value = null
            libraryRepo.searchLocalIndex("")
            refreshStorageSummary()
            val copied = !res.isSuccess || mirrorLibraries()
            res.onSuccess {
                _snackbarMessage.value = "Installed ${it.name} v${it.version}" + if (copied) "" else " (copy to output folder failed)"
            }.onFailure {
                _snackbarMessage.value = it.message ?: "Library install failed"
            }
        }
    }

    fun removeLibrary(lib: InstalledLibraryEntity) {
        viewModelScope.launch {
            libraryRepo.removeLibrary(lib)
            libraryRepo.searchLocalIndex("")
            refreshStorageSummary()
            _snackbarMessage.value = "Removed ${lib.name}"
        }
    }

    fun installToolchain(tc: ToolchainInfo) {
        refreshConnectivity()
        viewModelScope.launch {
            var targetTc = tc
            if (targetTc.downloadUrl.isBlank() && storage.isOnline()) {
                _packageTaskProgress.value = 0.03f
                _packageTaskStatus.value = "Syncing board indexes to resolve download URL..."
                boardRepo.refreshRemoteIndexes { status -> _packageTaskStatus.value = status }
                targetTc = toolchainManager.toolchainsFlow.value.firstOrNull { it.id == tc.id }
                    ?: boardRepo.indexToolchainsFlow.value.firstOrNull {
                        ToolchainManager.canonicalIdFor(it.id) == tc.id
                    } ?: tc
            }
            val res = toolchainManager.installToolchain(targetTc) { pct, msg ->
                _packageTaskProgress.value = pct
                _packageTaskStatus.value = msg
            }
            _packageTaskProgress.value = null
            _packageTaskStatus.value = null
            val cur = settingsRepo.settingsFlow.first()
            toolchainManager.refreshToolchainInventory(
                boardRepo.indexToolchainsFlow.value,
                cur.customToolchainDir,
                cur.verifiedToolchains,
            )
            refreshStorageSummary()
            res.onSuccess {
                _snackbarMessage.value = "Extracted ${targetTc.name}. ${it.probeDiagnostic}"
            }.onFailure {
                _snackbarMessage.value = it.message ?: "Toolchain install failed"
            }
        }
    }

    fun removeToolchain(toolchainId: String) {
        viewModelScope.launch {
            toolchainManager.removeToolchain(toolchainId)
            settingsRepo.clearVerifiedToolchainCompilation(toolchainId)
            val cur = settingsRepo.settingsFlow.first()
            toolchainManager.refreshToolchainInventory(
                boardRepo.indexToolchainsFlow.value,
                cur.customToolchainDir,
                cur.verifiedToolchains,
            )
            refreshStorageSummary()
            _snackbarMessage.value = "Removed toolchain"
        }
    }

    fun reProbeToolchains() {
        viewModelScope.launch {
            val cur = settingsRepo.settingsFlow.first()
            toolchainManager.refreshToolchainInventory(
                boardRepo.indexToolchainsFlow.value,
                cur.customToolchainDir,
                cur.verifiedToolchains,
            )
            _snackbarMessage.value = "Re-probed local toolchain executables"
        }
    }

    fun runApi36ExecutionPoc() {
        if (_isRunningPoc.value) return
        viewModelScope.launch {
            _isRunningPoc.value = true
            runCatching {
                toolchainManager.runApi36ExecutionPoc(settings.value.customToolchainDir)
            }.onSuccess { report ->
                _api36PocReport.value = report
                val compileCheck = report.checks.firstOrNull { it.id == "subprocess_compile" }
                if (compileCheck?.passed == true) {
                    settingsRepo.recordVerifiedToolchainCompilation(
                        "ardroid:builtin-avrcc",
                        compileCheck.summary,
                    )
                }
                val cur = settingsRepo.settingsFlow.first()
                toolchainManager.refreshToolchainInventory(
                    boardRepo.indexToolchainsFlow.value,
                    cur.customToolchainDir,
                    cur.verifiedToolchains,
                )
                val passedCount = report.checks.count { it.passed }
                _snackbarMessage.value = "API ${report.sdkInt} PoC complete: $passedCount/${report.checks.size} checks passed"
            }.onFailure { err ->
                _snackbarMessage.value = "API PoC failed: ${err.message}"
            }
            _isRunningPoc.value = false
        }
    }

    // --- USB & Serial Monitor ---

    fun refreshUsbDevices() = usbManager.refreshDevices()
    fun selectUsbDevice(deviceId: Int) = usbManager.selectDevice(deviceId)
    fun requestUsbPermission(deviceId: Int) = usbManager.requestPermission(deviceId)

    fun connectSerial(baudRate: Int) {
        val devId = selectedUsbDeviceId.value ?: usbDevices.value.firstOrNull()?.deviceId
        if (devId == null) {
            _snackbarMessage.value = "No USB serial device detected"
            return
        }
        serialMonitor.connect(devId, baudRate, viewModelScope)
    }

    fun disconnectSerial() = serialMonitor.disconnect()
    fun sendSerialText(text: String) = serialMonitor.sendText(text, settings.value.serialSendNewline)

    // --- Storage Cleanup ---

    fun clearBuildArtifacts() {
        viewModelScope.launch {
            val freed = storage.clearBuildArtifacts()
            refreshStorageSummary()
            _snackbarMessage.value = "Cleared ${WorkspaceStorageManager.formatBytes(freed)} of build artifacts"
        }
    }

    fun clearTempCache() {
        viewModelScope.launch {
            val freed = storage.clearTempCache()
            refreshStorageSummary()
            _snackbarMessage.value = "Cleared ${WorkspaceStorageManager.formatBytes(freed)} of temp cache"
        }
    }
}
