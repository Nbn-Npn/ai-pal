package com.aipal.transcriber.ui.main

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.res.painterResource
import com.aipal.transcriber.R
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Eco
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aipal.transcriber.data.BatteryMode
import com.aipal.transcriber.data.LanguageMode
import com.aipal.transcriber.data.SpeakerFilter
import com.aipal.transcriber.data.TranscriptEntry
import com.aipal.transcriber.data.VoiceProfileState
import com.aipal.transcriber.service.ServiceStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainScreenViewModel = viewModel()
) {
    val context = LocalContext.current
    val serviceStatus by viewModel.serviceStatus.collectAsState()
    val livePreview by viewModel.livePreview.collectAsState()
    val notepadState by viewModel.notepadState.collectAsState()
    val voiceProfile by viewModel.voiceProfile.collectAsState()
    val allEntries by viewModel.allEntries.collectAsState()
    val filteredEntries by viewModel.filteredEntries.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val speakerFilter by viewModel.speakerFilter.collectAsState()
    val enrollmentState by viewModel.enrollmentState.collectAsState()
    val playingEntryId by viewModel.playingEntryId.collectAsState()

    var showSettingsSheet by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            pendingAction?.invoke()
        } else {
            Toast.makeText(context, "Microphone permission is needed to transcribe.", Toast.LENGTH_LONG).show()
        }
        pendingAction = null
    }

    fun runWithMicPermission(action: () -> Unit) {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) {
            action()
        } else {
            pendingAction = action
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    val pm = remember { context.getSystemService(Context.POWER_SERVICE) as PowerManager }
    var isIgnoringBatteryOpt by remember {
        mutableStateOf(pm.isIgnoringBatteryOptimizations(context.packageName))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF1D4ED8)),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_launcher_foreground),
                                contentDescription = "AI Pal Logo",
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text("AI Pal", fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.clickable { showSettingsSheet = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.WifiOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = when (voiceProfile.languageMode) {
                                        LanguageMode.NEPALI_PRIMARY -> "NE + EN"
                                        LanguageMode.NEPALI_ENGLISH_AUTO -> "Auto NE/EN"
                                        LanguageMode.ENGLISH_ONLY -> "EN"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            val shareIntent = viewModel.buildExportShareIntent()
                            if (shareIntent != null) {
                                context.startActivity(Intent.createChooser(shareIntent, "Export Transcripts (.txt)"))
                            } else {
                                Toast.makeText(context, "No transcripts to export yet.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "Export .txt")
                    }
                    IconButton(onClick = { showSettingsSheet = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "Voice & Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            ListenerControlCard(
                status = serviceStatus,
                voiceProfile = voiceProfile,
                isIgnoringBatteryOpt = isIgnoringBatteryOpt,
                onStart = { runWithMicPermission { viewModel.startListening() } },
                onStop = { viewModel.stopListening() },
                onTogglePause = { viewModel.togglePause() },
                onRequestBatteryExemption = {
                    requestBatteryOptimizationExemption(context)
                    isIgnoringBatteryOpt = pm.isIgnoringBatteryOptimizations(context.packageName)
                }
            )

            Spacer(Modifier.height(8.dp))

            // Quick Testing Mode Switch: Speaker Mode vs Continuous Mode (no speaker ID / no VAD chop)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !voiceProfile.continuousTestMode,
                    onClick = { viewModel.setContinuousTestMode(false) },
                    modifier = Modifier.weight(1f),
                    leadingIcon = { Icon(Icons.Default.Group, null, Modifier.size(16.dp)) },
                    label = { Text("Speaker Mode", maxLines = 1) }
                )
                FilterChip(
                    selected = voiceProfile.continuousTestMode,
                    onClick = { viewModel.setContinuousTestMode(true) },
                    modifier = Modifier.weight(1f),
                    leadingIcon = { Icon(Icons.Default.GraphicEq, null, Modifier.size(16.dp)) },
                    label = { Text("Continuous (Test)", maxLines = 1) }
                )
            }

            Spacer(Modifier.height(8.dp))

            if (voiceProfile.continuousTestMode) {
                // Full-screen Real-Time Notepad Document View (for testing — separate from Speaker Timeline)
                val scrollState = rememberScrollState()
                val fullDisplayText = buildString {
                    append(notepadState.committedText)
                    if (notepadState.livePartialText.isNotBlank()) {
                        if (isNotEmpty()) append(" ")
                        append(notepadState.livePartialText)
                    }
                }

                LaunchedEffect(fullDisplayText.length) {
                    scrollState.animateScrollTo(scrollState.maxValue)
                }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(bottom = 12.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    "Live Notepad (Real-Time)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "Nepali + English Codemix RNN-T • live real-time",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = {
                                        if (fullDisplayText.isNotBlank()) {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("AI Pal Notepad", fullDisplayText))
                                            Toast.makeText(context, "Copied notepad text", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy all", modifier = Modifier.size(18.dp))
                                }
                                IconButton(
                                    onClick = { viewModel.clearNotepad() },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = "Clear notepad", modifier = Modifier.size(18.dp))
                                }
                            }
                        }

                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(10.dp))

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .verticalScroll(scrollState)
                        ) {
                            if (fullDisplayText.isBlank()) {
                                Text(
                                    text = "Start listening and speak in Nepali or English...\nYour words will appear here continuously in real time like a notepad.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Column {
                                    if (notepadState.committedText.isNotBlank()) {
                                        Text(
                                            text = notepadState.committedText,
                                            style = MaterialTheme.typography.bodyLarge
                                        )
                                    }
                                    if (notepadState.livePartialText.isNotBlank()) {
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            text = notepadState.livePartialText,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
            AnimatedVisibility(visible = !voiceProfile.isEnrolled || enrollmentState.isRecording) {
                VoiceEnrollmentBanner(
                    voiceProfile = voiceProfile,
                    enrollmentState = enrollmentState,
                    onEnrollClick = { runWithMicPermission { viewModel.startVoiceEnrollment() } },
                    onOpenSettings = { showSettingsSheet = true }
                )
            }

            if (!voiceProfile.isEnrolled || enrollmentState.isRecording) {
                Spacer(Modifier.height(10.dp))
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = viewModel::setSearchQuery,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search Nepali / English transcripts...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.setSearchQuery("") }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp)
            )

            Spacer(Modifier.height(8.dp))

            val meCount = remember(allEntries) { allEntries.count { it.isMe } }
            val otherCount = remember(allEntries) { allEntries.count { !it.isMe } }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = speakerFilter == SpeakerFilter.ALL,
                    onClick = { viewModel.setSpeakerFilter(SpeakerFilter.ALL) },
                    label = { Text("All (${allEntries.size})") }
                )
                FilterChip(
                    selected = speakerFilter == SpeakerFilter.ME,
                    onClick = { viewModel.setSpeakerFilter(SpeakerFilter.ME) },
                    leadingIcon = { Icon(Icons.Default.Person, null, Modifier.size(16.dp)) },
                    label = { Text("Me ($meCount)") }
                )
                FilterChip(
                    selected = speakerFilter == SpeakerFilter.OTHER,
                    onClick = { viewModel.setSpeakerFilter(SpeakerFilter.OTHER) },
                    leadingIcon = { Icon(Icons.Default.Group, null, Modifier.size(16.dp)) },
                    label = { Text("Others ($otherCount)") }
                )
            }

            Spacer(Modifier.height(6.dp))

            // Real-time live speaking card in Speaker Mode while someone is speaking!
            AnimatedVisibility(visible = livePreview.isSpeaking && livePreview.liveText.isNotBlank()) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.85f)
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF22C55E))
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Live (${livePreview.speakerLabel})...",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = livePreview.liveText,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }

            if (filteredEntries.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.GraphicEq,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.outline
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = if (allEntries.isEmpty())
                                "Tap Start Listening to transcribe Nepali & English locally.\nUp to 2 speakers separated automatically."
                            else
                                "No matching transcripts.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                val grouped = remember(filteredEntries) {
                    filteredEntries.groupBy { it.dateKey }
                }
                val todayKey = remember {
                    SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    grouped.forEach { (dateKey, dayEntries) ->
                        item(key = "header_$dateKey") {
                            Text(
                                text = if (dateKey == todayKey) "Today • $dateKey" else dateKey,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                            )
                        }
                        items(dayEntries, key = { it.id }) { entry ->
                            TranscriptCard(
                                entry = entry,
                                isPlaying = playingEntryId == entry.id,
                                onTogglePlay = { viewModel.togglePlayClip(entry) },
                                onToggleSpeaker = { viewModel.toggleSpeaker(entry) },
                                onCopy = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("Transcript", "[${entry.speakerLabel}] ${entry.text}"))
                                    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                                },
                                onDelete = { viewModel.deleteEntry(entry.id) }
                            )
                        }
                    }
                }
            }
            }
        }
    }

    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            VoiceAndSettingsSheet(
                voiceProfile = voiceProfile,
                enrollmentState = enrollmentState,
                isIgnoringBatteryOpt = isIgnoringBatteryOpt,
                onEnrollClick = { runWithMicPermission { viewModel.startVoiceEnrollment() } },
                onClearVoice = { viewModel.clearVoiceProfile() },
                onThresholdChange = { viewModel.setSpeakerThreshold(it) },
                onLanguageModeChange = { viewModel.setLanguageMode(it) },
                onBatteryModeChange = { viewModel.setBatteryMode(it) },
                onSeparateTwoSpeakersChange = { viewModel.setSeparateTwoSpeakers(it) },
                onAutoBootChange = { viewModel.setAutoStartOnBoot(it) },
                onBatteryOptClick = {
                    requestBatteryOptimizationExemption(context)
                    isIgnoringBatteryOpt = pm.isIgnoringBatteryOptimizations(context.packageName)
                },
                onClearAllTranscripts = {
                    showSettingsSheet = false
                    showClearConfirm = true
                }
            )
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Delete all transcripts?") },
            text = { Text("This permanently deletes all saved transcripts and daily .txt log files on this phone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAllTranscripts()
                        showClearConfirm = false
                    }
                ) {
                    Text("Delete All", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ListenerControlCard(
    status: ServiceStatus,
    voiceProfile: VoiceProfileState,
    isIgnoringBatteryOpt: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onTogglePause: () -> Unit,
    onRequestBatteryExemption: () -> Unit
) {
    val animatedLevel by animateFloatAsState(
        targetValue = if (status.isRunning && !status.isPaused && !status.isLowBatteryPaused) status.audioLevel else 0f,
        label = "audioLevel"
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (status.isRunning && !status.isPaused && !status.isLowBatteryPaused)
                MaterialTheme.colorScheme.primaryContainer
            else
                MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    status.isLoadingModels -> MaterialTheme.colorScheme.tertiary
                                    status.isLowBatteryPaused -> Color(0xFFEF4444)
                                    status.isRunning && !status.isPaused && status.isSpeechDetected -> Color(0xFF22C55E)
                                    status.isRunning && !status.isPaused && status.isEcoIdle -> Color(0xFF10B981)
                                    status.isRunning && !status.isPaused -> MaterialTheme.colorScheme.primary
                                    status.isRunning && status.isPaused -> Color(0xFFF59E0B)
                                    else -> MaterialTheme.colorScheme.outline
                                }
                            )
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = when {
                                status.isLoadingModels -> "Loading Nepali/EN AI models..."
                                status.isLowBatteryPaused -> "Paused (Low Battery Saver)"
                                status.isRunning && status.isPaused -> "Background Listener Paused"
                                status.isRunning && status.isSpeechDetected -> "Speech Detected • Transcribing"
                                status.isRunning && status.isEcoIdle -> "Eco Idle • Waiting for Speech"
                                status.isRunning -> "Listening in Background"
                                else -> "Background Listener Off"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (status.errorMessage != null) {
                            Text(
                                text = status.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        } else if (status.lastSnippet.isNotBlank() && status.isRunning) {
                            Text(
                                text = status.lastSnippet,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (status.isRunning && !status.isLoadingModels) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.Eco,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "${voiceProfile.batteryMode.label} • ${if (voiceProfile.separateTwoSpeakers) "2-Speaker Split" else "Single Speaker"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                if (status.isLoadingModels) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                }
            }

            if (status.isRunning && !status.isLoadingModels) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { animatedLevel },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!status.isRunning) {
                    Button(
                        onClick = onStart,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Mic, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Start Background Listening")
                    }
                } else {
                    FilledTonalButton(
                        onClick = onTogglePause,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            if (status.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = null
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (status.isPaused) "Resume" else "Pause")
                    }
                    Button(
                        onClick = onStop,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Stop")
                    }
                }
            }

            if (!isIgnoringBatteryOpt) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onRequestBatteryExemption,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Allow Unrestricted Background Run", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun VoiceEnrollmentBanner(
    voiceProfile: VoiceProfileState,
    enrollmentState: EnrollmentUiState,
    onEnrollClick: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.RecordVoiceOver,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (enrollmentState.isRecording) "Recording Your Voice..." else "Separate Me vs. Others",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Text(
                        text = enrollmentState.message
                            ?: "Record a 5s sample in your natural Nepali/English voice so AI Pal identifies YOU.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }

            if (enrollmentState.isRecording) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Speak naturally: \"Namaste, yo mero aawaj ho. Maile phone ma offline transcription set up gardai chu, Nepali ra English duitai ko lagi.\"",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { enrollmentState.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                )
            } else {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onEnrollClick,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.Mic, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (voiceProfile.isEnrolled) "Add Sample (5s)" else "Enroll My Voice (5s)")
                    }
                    if (voiceProfile.isEnrolled) {
                        TextButton(onClick = onOpenSettings) {
                            Text("Tune")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TranscriptCard(
    entry: TranscriptEntry,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit
) {
    val timeText = remember(entry.timestampMs) {
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(entry.timestampMs))
    }
    val durationSecText = remember(entry.durationMs) {
        String.format(Locale.US, "%.1fs", entry.durationMs / 1000f)
    }

    val containerColor = if (entry.isMe) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    }

    val badgeColor = if (entry.isMe) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.secondary
    }

    val badgeTextColor = if (entry.isMe) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSecondary
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        color = badgeColor,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.clickable { onToggleSpeaker() }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                if (entry.isMe) Icons.Default.Person else Icons.Default.Group,
                                contentDescription = null,
                                modifier = Modifier.size(13.dp),
                                tint = badgeTextColor
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = entry.speakerLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = badgeTextColor
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (entry.similarity > 0f) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "${(entry.similarity * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (entry.audioPath != null) {
                        Surface(
                            color = if (isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .clickable { onTogglePlay() }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                                    contentDescription = if (isPlaying) "Stop clip" else "Play clip",
                                    modifier = Modifier.size(15.dp),
                                    tint = if (isPlaying) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = if (isPlaying) "Stop" else durationSecText,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = if (isPlaying) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                    IconButton(onClick = onCopy, modifier = Modifier.size(30.dp)) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = "Copy",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "Delete",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            Text(
                text = entry.text,
                style = MaterialTheme.typography.bodyLarge
            )
        }
    }
}

@Composable
private fun VoiceAndSettingsSheet(
    voiceProfile: VoiceProfileState,
    enrollmentState: EnrollmentUiState,
    isIgnoringBatteryOpt: Boolean,
    onEnrollClick: () -> Unit,
    onClearVoice: () -> Unit,
    onThresholdChange: (Float) -> Unit,
    onLanguageModeChange: (LanguageMode) -> Unit,
    onBatteryModeChange: (BatteryMode) -> Unit,
    onSeparateTwoSpeakersChange: (Boolean) -> Unit,
    onAutoBootChange: (Boolean) -> Unit,
    onBatteryOptClick: () -> Unit,
    onClearAllTranscripts: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 32.dp)
    ) {
        Text(
            "Language, Voice & Battery",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "100% offline: AI Lab Nepal IndicConformer RNN-T (Nepali Devanagari + English Codemix int8), Silero Neural VAD, Pyannote 3.0 (2-speaker split), CAM++ Speaker ID.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(16.dp))

        // Language Mode Section
        Text("Language Mode (Nepali & English Only)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        LanguageMode.entries.forEach { mode ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onLanguageModeChange(mode) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = voiceProfile.languageMode == mode,
                    onClick = { onLanguageModeChange(mode) }
                )
                Column(modifier = Modifier.padding(start = 6.dp)) {
                    Text(mode.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(mode.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))

        // 2-Speaker Mixed Speech Separation
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Separate Mixed Speech (Up to 2 Speakers)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "Uses Pyannote 3.0 diarization to split 2 people talking and transcribe each speaker separately",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = voiceProfile.separateTwoSpeakers,
                onCheckedChange = onSeparateTwoSpeakersChange
            )
        }

        Spacer(Modifier.height(14.dp))

        // Voice Enrollment
        Text(
            text = "My Voice Profile (${voiceProfile.sampleCount} sample${if (voiceProfile.sampleCount == 1) "" else "s"})",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(6.dp))

        if (enrollmentState.isRecording) {
            Text(
                "Speak naturally in Nepali/English for 5 seconds...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { enrollmentState.progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
            )
        } else {
            if (enrollmentState.message != null) {
                Text(
                    text = enrollmentState.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enrollmentState.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(6.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onEnrollClick, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Mic, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (voiceProfile.isEnrolled) "Add Sample (5s)" else "Enroll My Voice (5s)")
                }
                if (voiceProfile.isEnrolled) {
                    OutlinedButton(onClick = onClearVoice) {
                        Icon(Icons.Default.MicOff, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Reset")
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Me vs. Other Match Threshold", style = MaterialTheme.typography.titleSmall)
            Text(
                "${(voiceProfile.threshold * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = voiceProfile.threshold,
            onValueChange = onThresholdChange,
            valueRange = 0.25f..0.75f
        )

        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))

        // Battery Optimization Mode
        Text("Battery Optimization Mode", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        BatteryMode.entries.forEach { mode ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onBatteryModeChange(mode) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = voiceProfile.batteryMode == mode,
                    onClick = { onBatteryModeChange(mode) }
                )
                Column(modifier = Modifier.padding(start = 6.dp)) {
                    Text(mode.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(mode.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Auto-start after reboot", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Resume background listening when phone restarts",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = voiceProfile.autoStartOnBoot,
                onCheckedChange = onAutoBootChange
            )
        }

        if (!isIgnoringBatteryOpt) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onBatteryOptClick,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.BatteryChargingFull, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Disable OS Battery Optimization")
            }
        }

        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onClearAllTranscripts,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
        ) {
            Icon(Icons.Default.DeleteSweep, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Clear All Saved Transcripts")
        }
    }
}

@SuppressLint("BatteryLife")
private fun requestBatteryOptimizationExemption(context: Context) {
    runCatching {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        context.startActivity(intent)
    }.onFailure {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
