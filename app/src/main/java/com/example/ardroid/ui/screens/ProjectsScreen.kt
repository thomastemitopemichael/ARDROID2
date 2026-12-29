package com.example.ardroid.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.PlatformFamily
import com.example.ardroid.extensions.ExtensionRegistry
import com.example.ardroid.core.model.ProjectBuildSystem
import com.example.ardroid.core.model.StorageSummary
import com.example.ardroid.storage.ProjectEntity
import com.example.ardroid.storage.WorkspaceStorageManager
import java.text.DateFormat
import java.util.Date

private enum class ProjectSort(val label: String) { RECENT("Recent"), NAME("Name"), CONTROLLER("Controller") }

private enum class ProjectView(val label: String) { GRID("Grid"), LIST("List"), COMPACT("Compact") }

private fun familyName(stored: String): String =
    PlatformFamily.entries.firstOrNull { it.name == stored }?.shortTag ?: stored

@Composable
fun ProjectsScreen(
    projects: List<ProjectEntity>,
    activeProject: ProjectEntity?,
    boards: List<BoardSpec>,
    storageSummary: StorageSummary?,
    onOpenProject: (ProjectEntity) -> Unit,
    onCreateProject: (String, PlatformFamily, ProjectBuildSystem, String) -> Unit,
    onRenameProject: (ProjectEntity, String) -> Unit,
    onDuplicateProject: (ProjectEntity) -> Unit,
    onDeleteProject: (ProjectEntity) -> Unit,
    onDeleteProjects: (List<ProjectEntity>) -> Unit,
    onImportZip: (String, Uri, String?) -> Unit,
    zipName: (Uri) -> String,
    onExportZip: (Uri) -> Unit,
    onNavigateToEditor: () -> Unit,
    enabledExtensions: Set<String> = emptySet(),
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<ProjectEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<ProjectEntity?>(null) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var sortMode by rememberSaveable { mutableStateOf(ProjectSort.RECENT) }
    var familyFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var confirmBulkDelete by remember { mutableStateOf(false) }
    val selected = projects.filter { it.id in selectedIds }
    val viewPrefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("projects_view", 0)
    var viewMode by remember {
        mutableStateOf(ProjectView.entries.firstOrNull { it.name == viewPrefs.getString("mode", null) } ?: ProjectView.GRID)
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) pendingImportUri = uri
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) onExportZip(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Firmware Projects",
                    style = MaterialTheme.typography.headlineMedium,
                )
                Text(
                    text = "Offline-ready AVR, ESP32, and RP2040/RP2350 workspaces",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { importLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
                    modifier = Modifier.testTag("import_project_button"),
                ) {
                    Icon(Icons.Default.UploadFile, contentDescription = "Import ZIP", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import")
                }
                Button(
                    onClick = { showCreateDialog = true },
                    modifier = Modifier.testTag("new_project_button"),
                ) {
                    Icon(Icons.Default.Add, contentDescription = "New Project", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New")
                }
            }
        }

        if (storageSummary != null) {
            Spacer(Modifier.height(12.dp))
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "IDE Storage: ${WorkspaceStorageManager.formatBytes(storageSummary.totalIdeBytes)}",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = "Device Free: ${WorkspaceStorageManager.formatBytes(storageSummary.availableDeviceBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (projects.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Default.FolderZip,
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("No firmware projects yet", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Create a new Arduino, ESP32, or Pico project or import an existing ZIP.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            // Ignore a saved filter once no project of that controller is left.
            val activeFilter = familyFilter?.takeIf { f -> projects.any { it.platformFamily == f } }
            val familyCounts = projects.groupingBy { it.platformFamily }.eachCount().toList().sortedBy { familyName(it.first) }
            val matching = projects.filter { p ->
                (activeFilter == null || p.platformFamily == activeFilter) &&
                    (query.isBlank() || p.name.contains(query.trim(), ignoreCase = true) ||
                        boards.firstOrNull { it.id == p.targetBoardId }?.name?.contains(query.trim(), ignoreCase = true) == true)
            }
            // One untitled section, or one section per controller type.
            val sections: List<Pair<String?, List<ProjectEntity>>> = when (sortMode) {
                ProjectSort.RECENT -> listOf(null to matching.sortedByDescending { it.updatedAt })
                ProjectSort.NAME -> listOf(null to matching.sortedBy { it.name.lowercase() })
                ProjectSort.CONTROLLER -> matching.sortedByDescending { it.updatedAt }
                    .groupBy { familyName(it.platformFamily) }
                    .toSortedMap()
                    .map { (family, list) -> family to list }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search by project or board") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = activeFilter == null,
                    onClick = { familyFilter = null },
                    label = { Text("All (${projects.size})") },
                )
                familyCounts.forEach { (family, count) ->
                    FilterChip(
                        selected = activeFilter == family,
                        onClick = { familyFilter = family },
                        label = { Text("${familyName(family)} ($count)") },
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text("Sort:", style = MaterialTheme.typography.labelMedium)
                ProjectSort.entries.forEach { mode ->
                    FilterChip(selected = sortMode == mode, onClick = { sortMode = mode }, label = { Text(mode.label) })
                }
                Spacer(Modifier.width(12.dp))
                Text("View:", style = MaterialTheme.typography.labelMedium)
                ProjectView.entries.forEach { mode ->
                    FilterChip(
                        selected = viewMode == mode,
                        onClick = {
                            viewMode = mode
                            viewPrefs.edit().putString("mode", mode.name).apply()
                        },
                        label = { Text(mode.label) },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (selected.isEmpty()) "Tick projects to delete several" else "${selected.size} selected",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { selectedIds = selectedIds + matching.map { it.id } },
                    enabled = matching.any { it.id !in selectedIds },
                ) { Text("Select all") }
                if (selected.isNotEmpty()) {
                    TextButton(onClick = { selectedIds = emptySet() }) { Text("Cancel") }
                    Button(onClick = { confirmBulkDelete = true }) { Text("Delete (${selected.size})") }
                }
            }

            if (matching.isEmpty()) {
                Text("No projects match.", style = MaterialTheme.typography.bodyMedium)
            }
            LazyVerticalGrid(
                columns = if (viewMode == ProjectView.GRID) GridCells.Adaptive(minSize = 320.dp) else GridCells.Fixed(1),
                contentPadding = PaddingValues(bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(if (viewMode == ProjectView.COMPACT) 2.dp else 10.dp),
            ) {
                sections.forEach { (title, list) ->
                    if (title != null) {
                        item(key = "header:$title", span = { GridItemSpan(maxLineSpan) }) {
                            Text("$title (${list.size})", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    items(list, key = { it.id }) { proj ->
                        val isSelected = activeProject?.id == proj.id
                        val boardName = boards.firstOrNull { it.id == proj.targetBoardId }?.name ?: proj.targetBoardId
                        val buildSystem = runCatching { ProjectBuildSystem.valueOf(proj.buildSystem).label }
                            .getOrDefault(proj.buildSystem)

                        val toggle = {
                            selectedIds = if (proj.id in selectedIds) selectedIds - proj.id else selectedIds + proj.id
                        }

                        if (viewMode == ProjectView.COMPACT) {
                            // One line per project; the other actions are in the Grid and List views.
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                    )
                                    .clickable {
                                        if (selected.isEmpty()) {
                                            onOpenProject(proj)
                                            onNavigateToEditor()
                                        } else {
                                            toggle()
                                        }
                                    }
                                    .testTag("project_card_${proj.name}"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = proj.id in selectedIds, onCheckedChange = { toggle() })
                                Text(proj.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    boardName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                )
                            }
                        } else Card(
                            // While selecting, tapping a card ticks it instead of opening it.
                            onClick = {
                                if (selected.isEmpty()) {
                                    onOpenProject(proj)
                                    onNavigateToEditor()
                                } else {
                                    toggle()
                                }
                            },
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            ),
                            border = if (isSelected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("project_card_${proj.name}"),
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(
                                            Icons.Default.Code,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column {
                                            Text(
                                                text = proj.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "$buildSystem • ${proj.activeFileRelativePath} • edited ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(proj.updatedAt))}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    Checkbox(checked = proj.id in selectedIds, onCheckedChange = { toggle() })
                                    if (isSelected) {
                                        AssistChip(
                                            onClick = onNavigateToEditor,
                                            label = { Text("Active") },
                                        )
                                    }
                                }

                                Spacer(Modifier.height(8.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Memory,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.secondary,
                                    )
                                    Text(
                                        text = boardName,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                }

                                Spacer(Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FilledTonalButton(
                                        onClick = {
                                            onOpenProject(proj)
                                            onNavigateToEditor()
                                        },
                                    ) {
                                        Text("Open in Editor")
                                    }
                                    Row {
                                        IconButton(onClick = { renameTarget = proj }) {
                                            Icon(Icons.Default.Edit, contentDescription = "Rename project")
                                        }
                                        IconButton(onClick = { onDuplicateProject(proj) }) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = "Duplicate project")
                                        }
                                        IconButton(
                                            onClick = {
                                                onOpenProject(proj)
                                                exportLauncher.launch("${proj.name}.zip")
                                            },
                                        ) {
                                            Icon(Icons.Default.Download, contentDescription = "Export project ZIP")
                                        }
                                        IconButton(onClick = { deleteTarget = proj }) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = "Delete project",
                                                tint = MaterialTheme.colorScheme.error,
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
    }

    if (showCreateDialog) {
        CreateProjectDialog(
            boards = boards,
            enabledExtensions = enabledExtensions,
            onDismiss = { showCreateDialog = false },
            onCreate = { name, family, sys, boardId ->
                showCreateDialog = false
                onCreateProject(name, family, sys, boardId)
                onNavigateToEditor()
            },
        )
    }

    renameTarget?.let { target ->
        var nameInput by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Project") },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Project Name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    onRenameProject(target, nameInput)
                    renameTarget = null
                }) {
                    Text("Rename")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete Project?") },
            text = { Text("Permanently remove '${target.name}' and all its source files from device storage?") },
            confirmButton = {
                Button(onClick = {
                    onDeleteProject(target)
                    deleteTarget = null
                }) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            },
        )
    }

    if (confirmBulkDelete && selected.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { confirmBulkDelete = false },
            title = { Text("Delete ${selected.size} project(s)?") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text("Their source files will be permanently removed from the app:")
                    selected.forEach { Text("• ${it.name}") }
                }
            },
            confirmButton = {
                Button(onClick = {
                    onDeleteProjects(selected)
                    selectedIds = emptySet()
                    confirmBulkDelete = false
                }) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmBulkDelete = false }) { Text("Cancel") }
            },
        )
    }

    pendingImportUri?.let { uri ->
        var importName by remember(uri) { mutableStateOf(zipName(uri).removeSuffix(".zip")) }
        var board by remember(uri) { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { pendingImportUri = null },
            title = { Text("Import Project Archive") },
            text = {
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                OutlinedTextField(
                    value = importName,
                    onValueChange = { importName = it },
                    label = { Text("Workspace Name") },
                    singleLine = true,
                )
                listOf(null to "Auto-detect", "arduino:avr:uno" to "Arduino Uno", "arduino:avr:nano" to "Arduino Nano",
                        "esp32:esp32:esp32" to "ESP32", "rp2040:rp2040:rpipico" to "Pico", "ch32v:ch32fun:ch32v003f4p6" to "CH32V003",
                    ).plus(
                        // STM8 chips appear once the STM8 extension is enabled.
                        boards.filter { it.family == PlatformFamily.STM8 }.map { it.id to it.mcu.uppercase() },
                    ).chunked(2).forEach { pair ->
                        androidx.compose.foundation.layout.Row {
                            pair.forEach { (id, label) ->
                                androidx.compose.material3.TextButton(onClick = { board = id }) { Text(if (board == id) "✓ $label" else label) }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    onImportZip(importName, uri, board)
                    pendingImportUri = null
                    onNavigateToEditor()
                }) {
                    Text("Import")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingImportUri = null }) { Text("Cancel") }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateProjectDialog(
    boards: List<BoardSpec>,
    onDismiss: () -> Unit,
    onCreate: (String, PlatformFamily, ProjectBuildSystem, String) -> Unit,
    enabledExtensions: Set<String>,
) {
    var name by remember { mutableStateOf("MyFirmware") }
    var selectedFamily by remember { mutableStateOf(PlatformFamily.ARDUINO_AVR) }
    var selectedBuildSystem by remember { mutableStateOf(ProjectBuildSystem.ARDUINO_SKETCH) }
    var familyExpanded by remember { mutableStateOf(false) }
    var boardExpanded by remember { mutableStateOf(false) }

    val matchingBoards = remember(selectedFamily, boards) {
        boards.filter { it.family == selectedFamily }.ifEmpty { boards }
    }
    var selectedBoard by remember(matchingBoards) { mutableStateOf(matchingBoards.firstOrNull()) }

    val availableBuildSystems = remember(selectedFamily) {
        when (selectedFamily) {
            PlatformFamily.ARDUINO_AVR -> listOf(ProjectBuildSystem.ARDUINO_SKETCH)
            PlatformFamily.ESP32 -> listOf(ProjectBuildSystem.ARDUINO_SKETCH, ProjectBuildSystem.ESP_IDF_CMAKE)
            PlatformFamily.RP_PICO, PlatformFamily.RP_PICO2 -> listOf(ProjectBuildSystem.PICO_SDK_CMAKE, ProjectBuildSystem.ARDUINO_SKETCH)
            PlatformFamily.STM8 -> listOf(ProjectBuildSystem.SDCC_C)
            PlatformFamily.CH32V -> listOf(ProjectBuildSystem.CH32FUN_C)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Embedded Project") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Project Name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_project_name_input"),
                )

                ExposedDropdownMenuBox(
                    expanded = familyExpanded,
                    onExpandedChange = { familyExpanded = !familyExpanded },
                ) {
                    OutlinedTextField(
                        value = selectedFamily.displayName,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Platform Family") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = familyExpanded) },
                        modifier = Modifier
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = familyExpanded,
                        onDismissRequest = { familyExpanded = false },
                    ) {
                        PlatformFamily.entries.filter { ExtensionRegistry.isFamilyAvailable(it, enabledExtensions) }.forEach { fam ->
                            DropdownMenuItem(
                                text = { Text(fam.displayName) },
                                onClick = {
                                    selectedFamily = fam
                                    selectedBuildSystem = when (fam) {
                                        PlatformFamily.ARDUINO_AVR -> ProjectBuildSystem.ARDUINO_SKETCH
                                        PlatformFamily.ESP32 -> ProjectBuildSystem.ARDUINO_SKETCH
                                        PlatformFamily.RP_PICO, PlatformFamily.RP_PICO2 -> ProjectBuildSystem.PICO_SDK_CMAKE
                                        PlatformFamily.STM8 -> ProjectBuildSystem.SDCC_C
                                        PlatformFamily.CH32V -> ProjectBuildSystem.CH32FUN_C
                                    }
                                    familyExpanded = false
                                },
                            )
                        }
                    }
                }

                ExposedDropdownMenuBox(
                    expanded = boardExpanded,
                    onExpandedChange = { boardExpanded = !boardExpanded },
                ) {
                    OutlinedTextField(
                        value = selectedBoard?.name ?: "Select board",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Target Board") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = boardExpanded) },
                        modifier = Modifier
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = boardExpanded,
                        onDismissRequest = { boardExpanded = false },
                    ) {
                        matchingBoards.forEach { b ->
                            DropdownMenuItem(
                                text = { Text("${b.name} (${b.mcu})") },
                                onClick = {
                                    selectedBoard = b
                                    boardExpanded = false
                                },
                            )
                        }
                    }
                }

                Text("Build System", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    availableBuildSystems.forEach { sys ->
                        val active = sys == selectedBuildSystem
                        if (active) {
                            Button(onClick = {}) { Text(sys.label, maxLines = 1) }
                        } else {
                            OutlinedButton(onClick = { selectedBuildSystem = sys }) {
                                Text(sys.label, maxLines = 1)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val boardId = selectedBoard?.id ?: "arduino:avr:uno"
                    onCreate(name, selectedFamily, selectedBuildSystem, boardId)
                },
                modifier = Modifier.testTag("confirm_create_project"),
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
