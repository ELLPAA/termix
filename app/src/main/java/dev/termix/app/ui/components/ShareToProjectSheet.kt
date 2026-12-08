package dev.termix.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.termix.app.engine.OutputExporter
import dev.termix.app.model.PendingShareItem
import dev.termix.app.model.RemoteFileEntry
import dev.termix.app.model.ShareCollisionPolicy
import dev.termix.app.model.TerminalThemeProfile
import dev.termix.app.model.UploadedShareResult
import dev.termix.app.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareToProjectSheet(
    pendingItems: List<PendingShareItem>,
    uploadedResults: List<UploadedShareResult>,
    isSshConnected: Boolean,
    liveRemoteCwd: String,
    targetRemoteDir: String,
    collisionPolicy: ShareCollisionPolicy,
    remoteFolderEntries: List<RemoteFileEntry>,
    isBrowsingRemote: Boolean,
    isUploading: Boolean,
    uploadBytesDone: Long,
    uploadBytesTotal: Long,
    theme: TerminalThemeProfile,
    onUpdateSingleFileName: (String) -> Unit,
    onChangeTargetDir: (String) -> Unit,
    onBrowseRemoteDir: (String) -> Unit,
    onCreateRemoteSubdir: (String) -> Unit,
    onChangeCollisionPolicy: (ShareCollisionPolicy) -> Unit,
    onConnectSshAndUpload: () -> Unit,
    onUploadNow: () -> Unit,
    onCopyUploadedPath: (String) -> Unit,
    onInsertUploadedPath: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent = Color(theme.accentColor)
    val green = Color(theme.ansiColors[2])
    val yellow = Color(theme.ansiColors[3])

    var showFolderPicker by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var singleNameDraft by remember(pendingItems.firstOrNull()?.id) {
        mutableStateOf(pendingItems.firstOrNull()?.fileName.orEmpty())
    }

    LaunchedEffect(showFolderPicker, isSshConnected) {
        if (showFolderPicker && isSshConnected) {
            onBrowseRemoteDir(targetRemoteDir)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CloudUpload, null, tint = accent)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Share to Termux Project (SFTP)",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (isSshConnected) "Active CWD: $liveRemoteCwd" else "SSH disconnected — items queued safely",
                        fontSize = 11.sp,
                        color = if (isSshConnected) accent else yellow,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Queued Share Items
            if (pendingItems.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Queued Items (${pendingItems.size})",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (pendingItems.size == 1) {
                            val item = pendingItems.first()
                            OutlinedTextField(
                                value = singleNameDraft,
                                onValueChange = {
                                    singleNameDraft = it
                                    onUpdateSingleFileName(it)
                                },
                                label = { Text("Filename") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("share_single_filename_input")
                            )
                            Text(
                                text = "${item.mimeType} • ${if (item.sizeBytes > 0) OutputExporter.formatByteSize(item.sizeBytes.toInt()) else "stream"}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontFamily = JetBrainsMonoFontFamily
                            )
                        } else {
                            pendingItems.forEach { item ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.InsertDriveFile, null, tint = accent, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = item.fileName,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (item.sizeBytes > 0) OutputExporter.formatByteSize(item.sizeBytes.toInt()) else item.mimeType,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Target Directory Selector + Quick Chips + Folder Browser
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Target Termux Folder", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        QuickDirChip("Current Shell Dir", targetRemoteDir == liveRemoteCwd, accent) {
                            onChangeTargetDir(liveRemoteCwd)
                            if (showFolderPicker && isSshConnected) onBrowseRemoteDir(liveRemoteCwd)
                        }
                        QuickDirChip("~", targetRemoteDir == "~", accent) {
                            onChangeTargetDir("~")
                            if (showFolderPicker && isSshConnected) onBrowseRemoteDir("~")
                        }
                        QuickDirChip("~/projects", targetRemoteDir == "~/projects", accent) {
                            onChangeTargetDir("~/projects")
                            if (showFolderPicker && isSshConnected) onBrowseRemoteDir("~/projects")
                        }
                    }

                    OutlinedTextField(
                        value = targetRemoteDir,
                        onValueChange = onChangeTargetDir,
                        label = { Text("Remote destination path") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showFolderPicker = !showFolderPicker },
                            enabled = isSshConnected,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(Icons.Default.Folder, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (showFolderPicker) "Hide Folders" else "Browse SFTP", fontSize = 11.5.sp)
                        }

                        if (isSshConnected) {
                            OutlinedButton(
                                onClick = { showNewFolderDialog = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Icon(Icons.Default.CreateNewFolder, null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("New Folder", fontSize = 11.5.sp)
                            }
                        }
                    }

                    AnimatedVisibility(visible = showFolderPicker && isSshConnected) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(8.dp))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                TextButton(
                                    onClick = {
                                        val parent = targetRemoteDir.trimEnd('/').substringBeforeLast('/', "~").ifBlank { "/" }
                                        onChangeTargetDir(parent)
                                        onBrowseRemoteDir(parent)
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Up", fontSize = 11.sp)
                                }
                                IconButton(
                                    onClick = { onBrowseRemoteDir(targetRemoteDir) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Default.Refresh, "Refresh folder", modifier = Modifier.size(15.dp))
                                }
                            }
                            if (isBrowsingRemote) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            } else {
                                val dirs = remoteFolderEntries.filter { it.isDirectory }
                                if (dirs.isEmpty()) {
                                    Text(
                                        "No subdirectories in $targetRemoteDir",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(4.dp)
                                    )
                                } else {
                                    LazyColumn(modifier = Modifier.height(140.dp)) {
                                        items(dirs, key = { it.path }) { entry ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        onChangeTargetDir(entry.path)
                                                        onBrowseRemoteDir(entry.path)
                                                    }
                                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(Icons.Default.Folder, null, tint = accent, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text(
                                                    text = entry.name,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 12.sp
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Collision Policy
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Overwrite Existing Files", fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                            Text(
                                text = if (collisionPolicy == ShareCollisionPolicy.AUTO_RENAME) {
                                    "Safe default: auto-renames collisions (file_1.ext)"
                                } else {
                                    "Warning: replaces matching filename directly"
                                },
                                fontSize = 10.5.sp,
                                color = if (collisionPolicy == ShareCollisionPolicy.OVERWRITE) yellow else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = collisionPolicy == ShareCollisionPolicy.OVERWRITE,
                            onCheckedChange = { overwrite ->
                                onChangeCollisionPolicy(
                                    if (overwrite) ShareCollisionPolicy.OVERWRITE else ShareCollisionPolicy.AUTO_RENAME
                                )
                            }
                        )
                    }
                }
            }

            if (isUploading) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (uploadBytesTotal > 0L) {
                        LinearProgressIndicator(
                            progress = { (uploadBytesDone.toFloat() / uploadBytesTotal.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Uploading… ${OutputExporter.formatByteSize(uploadBytesDone.toInt())} / ${OutputExporter.formatByteSize(uploadBytesTotal.toInt())}",
                            fontSize = 11.sp,
                            fontFamily = JetBrainsMonoFontFamily
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = "Uploading via SFTP… (${uploadBytesDone} B)",
                            fontSize = 11.sp,
                            fontFamily = JetBrainsMonoFontFamily
                        )
                    }
                }
            }

            if (pendingItems.isNotEmpty()) {
                if (isSshConnected) {
                    Button(
                        onClick = onUploadNow,
                        enabled = !isUploading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("share_upload_btn")
                    ) {
                        Icon(Icons.Default.CloudUpload, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Upload to Termux via SFTP", fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Button(
                        onClick = onConnectSshAndUpload,
                        enabled = !isUploading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("share_connect_and_upload_btn")
                    ) {
                        Icon(Icons.Default.RocketLaunch, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Connect Termux SSH & Upload", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Uploaded Results with Copy + Insert Path in Terminal
            if (uploadedResults.isNotEmpty()) {
                Surface(
                    color = green.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(0.8.dp, green.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CheckCircle, null, tint = green, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Uploaded ${uploadedResults.size} file(s) & copied relative path",
                                color = green,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        uploadedResults.forEach { res ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(8.dp))
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = res.relativePath,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${res.remoteFullPath} (${res.bytesUploaded} B)",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = { onCopyUploadedPath(res.shellEscapedRelativePath) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(32.dp)
                                    ) {
                                        Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(13.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Copy Path", fontSize = 11.sp)
                                    }
                                    Button(
                                        onClick = { onInsertUploadedPath(res.shellEscapedRelativePath) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .height(32.dp)
                                            .testTag("share_insert_path_btn")
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.Send, null, modifier = Modifier.size(13.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Insert Path in Terminal", fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewFolderDialog) {
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("Create Subfolder") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("Folder name") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val clean = newFolderName.trim()
                        showNewFolderDialog = false
                        newFolderName = ""
                        if (clean.isNotEmpty()) {
                            onCreateRemoteSubdir(clean)
                        }
                    }
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun QuickDirChip(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = if (selected) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(8.dp),
        modifier = if (selected) Modifier.border(0.75.dp, accent.copy(alpha = 0.5f), RoundedCornerShape(8.dp)) else Modifier
    ) {
        Text(
            text = label,
            color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}
