package com.omniforge.apparat.desktop.feature

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omniforge.apparat.core.jobs.ToolJobs
import com.omniforge.apparat.core.jobs.retained
import com.omniforge.apparat.core.model.ProcessState
import com.omniforge.apparat.core.theme.AccentVideo
import com.omniforge.apparat.core.theme.onPrimaryForAccent
import com.omniforge.apparat.core.ui.*
import com.omniforge.apparat.core.util.FileUtils
import com.omniforge.apparat.desktop.engine.AudioConvertFormat
import com.omniforge.apparat.desktop.engine.DesktopAudioTools
import com.omniforge.apparat.desktop.engine.JoinMode
import com.omniforge.apparat.desktop.platform.MediaProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private const val JOB_KEY = "audio_cut_join"

private enum class CutJoinMode(val label: String) { TRIM("Trim"), JOIN("Join"), SPLIT("Split") }

private enum class SplitBy(val label: String) { TIMES("At set times"), SILENCE("At silences") }

/** "1:23.5", "1:02:03" or "83.5" in seconds; null if it isn't a time. */
internal fun parseTime(text: String): Double? {
    val parts = text.trim().split(':')
    if (parts.size > 3 || parts.any { it.isBlank() }) return null
    val nums = parts.map { it.toDoubleOrNull()?.takeIf { n -> n >= 0 } ?: return null }
    if (nums.dropLast(1).any { it % 1.0 != 0.0 } || nums.drop(1).any { it >= 60 }) return null
    return nums.fold(0.0) { acc, n -> acc * 60 + n }
}

/** "m:ss" or "h:mm:ss", with tenths when there are any. */
internal fun formatTime(seconds: Double): String {
    val tenths = Math.round(seconds * 10)
    val s = tenths / 10
    val frac = if (tenths % 10 != 0L) ".${tenths % 10}" else ""
    return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d%s", s / 3600, s / 60 % 60, s % 60, frac)
    else String.format(Locale.ROOT, "%d:%02d%s", s / 60, s % 60, frac)
}

private fun describe(p: MediaProbe, size: Long): String {
    val codec = p.audioCodec?.removePrefix("pcm_")?.uppercase() ?: "?"
    val rate = p.audioSampleRate?.let { " • %.1f kHz".format(Locale.ROOT, it / 1000.0) }.orEmpty()
    return "$codec$rate • ${formatTime(p.durationSec)} • ${FileUtils.formatFileSize(size)}"
}

@Composable
private fun OptionsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(Modifier.padding(16.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun Heading(text: String) = Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

@Composable
private fun Hint(text: String, error: Boolean = false) = Text(
    text,
    style = MaterialTheme.typography.bodySmall,
    color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
)

@Composable
private fun TimeField(label: String, value: String, valid: Boolean, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        isError = !valid,
        shape = RoundedCornerShape(6.dp),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier
    )
}

@Composable
private fun ApplyButton(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.buttonColors(containerColor = AccentVideo, contentColor = onPrimaryForAccent(AccentVideo)),
        enabled = enabled
    ) {
        Icon(icon, contentDescription = null, tint = LocalContentColor.current)
        Spacer(Modifier.width(8.dp))
        Text(label, color = LocalContentColor.current, fontWeight = FontWeight.Bold)
    }
}

/**
 * Desktop-only: trim one audio file, join several in order, or split one into parts at set times
 * or at its silences. Keeps the source codec unless an output format is chosen.
 */
@Composable
fun AudioCutJoinScreen(initialUris: List<Uri> = emptyList(), onBack: () -> Unit) {
    val context = LocalContext.current
    var mode by retained(JOB_KEY, "mode") { mutableStateOf(if (initialUris.size >= 2) CutJoinMode.JOIN else CutJoinMode.TRIM) }
    val files = retained(JOB_KEY, "files") { mutableStateListOf<File>().apply { addAll(initialUris.map { it.file }.distinct()) } }
    val probes = retained(JOB_KEY, "probes") { mutableStateMapOf<String, MediaProbe?>() }
    var format by retained(JOB_KEY, "format") { mutableStateOf<AudioConvertFormat?>(null) }
    var start by retained(JOB_KEY, "start") { mutableStateOf("0:00") }
    var end by retained(JOB_KEY, "end") { mutableStateOf("") }
    var splitBy by retained(JOB_KEY, "splitBy") { mutableStateOf(SplitBy.SILENCE) }
    var splitTimes by retained(JOB_KEY, "splitTimes") { mutableStateOf("") }
    var noiseDb by retained(JOB_KEY, "noiseDb") { mutableIntStateOf(-35) }
    var minSilence by retained(JOB_KEY, "minSilence") { mutableDoubleStateOf(0.5) }
    var processState by retained(JOB_KEY, "processState") { mutableStateOf<ProcessState>(ProcessState.Idle) }

    // Files dropped on the window while the screen was kept from an earlier visit.
    LaunchedEffect(initialUris) {
        val dropped = initialUris.map { it.file }.filter { it !in files }
        if (dropped.isNotEmpty()) {
            files += dropped
            if (files.size >= 2) mode = CutJoinMode.JOIN
        }
    }
    LaunchedEffect(files.toList()) {
        for (f in files.toList()) if (f.path !in probes) probes[f.path] = withContext(Dispatchers.IO) { MediaProbe.of(f) }
    }

    val single = files.firstOrNull()
    val singleProbe = single?.let { probes[it.path] }
    // A new file to trim starts with its whole length selected.
    LaunchedEffect(single, singleProbe) {
        if (singleProbe != null && parseTime(end) == null) end = formatTime(singleProbe.durationSec)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            val picked = uris.map { it.file }
            if (mode == CutJoinMode.JOIN) files += picked.filter { it !in files }
            else {
                files.clear(); files += picked.distinct()
                start = "0:00"; end = ""
            }
            processState = ProcessState.Idle
        }
    }

    val busy = processState is ProcessState.Processing
    val hasSound = { f: File -> probes[f.path]?.let { it.audioCodec != null } == true }

    ToolScaffold(title = "Audio Cut & Join", categoryName = "Video & Audio", accentColor = AccentVideo, onBack = onBack, jobKey = JOB_KEY) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            BraunSegmentedControl(
                options = CutJoinMode.entries.toList(),
                selectedOption = mode,
                onOptionSelected = { mode = it; processState = ProcessState.Idle },
                labelForOption = { it.label },
                modifier = Modifier.fillMaxWidth()
            )

            if (mode == CutJoinMode.JOIN) {
                OptionsCard {
                    Heading("Files, in order (${files.size})")
                    if (files.isEmpty()) Hint("Add two or more audio or video files. They're joined top to bottom.")
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                        files.forEachIndexed { i, f ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("${i + 1}.", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, modifier = Modifier.width(28.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                    val p = probes[f.path]
                                    Hint(
                                        when {
                                            f.path !in probes -> "Reading..."
                                            p == null || p.audioCodec == null -> "No sound in this file. Remove it."
                                            else -> describe(p, f.length())
                                        },
                                        error = f.path in probes && !hasSound(f)
                                    )
                                }
                                IconButton(onClick = { files.add(i - 1, files.removeAt(i)) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Move up") }
                                IconButton(onClick = { files.add(i + 1, files.removeAt(i)) }, enabled = i < files.lastIndex) { Icon(Icons.Default.KeyboardArrowDown, "Move down") }
                                IconButton(onClick = { files.removeAt(i); processState = ProcessState.Idle }) { Icon(Icons.Default.Close, "Remove ${f.name}", Modifier.size(18.dp)) }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { picker.launch(arrayOf("audio/*", "video/*")) }, shape = RoundedCornerShape(6.dp), enabled = !busy) {
                            Icon(Icons.Default.LibraryMusic, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Add files…")
                        }
                        if (files.isNotEmpty()) TextButton(onClick = { files.clear(); processState = ProcessState.Idle }) { Text("Clear") }
                    }
                    val known = files.mapNotNull { probes[it.path] }
                    if (files.size >= 2 && known.size == files.size) {
                        Hint("Total ${formatTime(known.sumOf { it.durationSec })} • ${FileUtils.formatFileSize(files.sumOf { it.length() })}")
                        Hint(
                            if (format == null && DesktopAudioTools.canJoinLosslessly(known)) "These files match, so they're joined with no quality loss."
                            else "The files are resampled to 48 kHz stereo and encoded as ${(format ?: AudioConvertFormat.MP3).label}."
                        )
                    }
                }
            } else {
                FileSelectionCard(
                    fileName = single?.name,
                    fileSize = single?.length(),
                    fileDetails = singleProbe?.let { describe(it, single.length()) },
                    placeholderText = "Select Audio",
                    icon = Icons.Default.Audiotrack,
                    accentColor = AccentVideo,
                    onClick = { picker.launch(arrayOf("audio/*", "video/*")) }
                )
                if (files.size > 1) Hint("${mode.label} works on one file: the first of the ${files.size} you added.")
                if (single != null && single.path in probes && !hasSound(single)) {
                    Text("This file has no sound.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }

            val duration = singleProbe?.durationSec
            val startSec = parseTime(start)
            val endSec = parseTime(end)
            val cuts = splitTimes.split(',', ';', ' ', '\n').filter { it.isNotBlank() }.map { parseTime(it) }
            val cutsOk = cuts.none { it == null }

            if (mode == CutJoinMode.TRIM) {
                OptionsCard {
                    Heading("Keep")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TimeField("From", start, startSec != null, { start = it }, Modifier.weight(1f))
                        TimeField("To", end, endSec != null, { end = it }, Modifier.weight(1f))
                    }
                    when {
                        startSec == null || endSec == null -> Hint("Write times as 1:23, 1:23.5 or seconds (83).", error = true)
                        endSec <= startSec -> Hint("The end must be after the start.", error = true)
                        duration != null && startSec >= duration -> Hint("The file is only ${formatTime(duration)} long.", error = true)
                        else -> Hint("Keeps ${formatTime(minOf(endSec, duration ?: endSec) - startSec)}" + (duration?.let { " of ${formatTime(it)}" } ?: "") + ".")
                    }
                }
            }

            if (mode == CutJoinMode.SPLIT) {
                OptionsCard {
                    BraunSegmentedControl(
                        options = SplitBy.entries.toList(),
                        selectedOption = splitBy,
                        onOptionSelected = { splitBy = it },
                        labelForOption = { it.label },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (splitBy == SplitBy.TIMES) {
                        OutlinedTextField(
                            value = splitTimes,
                            onValueChange = { splitTimes = it },
                            label = { Text("Split at") },
                            placeholder = { Text("1:30, 3:00, 4:45") },
                            singleLine = true,
                            isError = !cutsOk,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        val inside = cuts.filterNotNull().filter { c -> duration == null || c in 0.05..(duration - 0.05) }.distinct()
                        Hint(
                            when {
                                !cutsOk -> "Write times as 1:23, 1:23.5 or seconds, separated by commas."
                                inside.isEmpty() -> "Add one or more times to cut at."
                                else -> "${inside.size + 1} parts, numbered in order, in one ZIP."
                            },
                            error = !cutsOk
                        )
                    } else {
                        Heading("Silence is quieter than")
                        BraunSegmentedControl(
                            options = listOf(-50, -40, -35, -30, -25),
                            selectedOption = noiseDb,
                            onOptionSelected = { noiseDb = it },
                            labelForOption = { "$it dB" },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Heading("For at least")
                        BraunSegmentedControl(
                            options = listOf(0.3, 0.5, 1.0, 2.0, 3.0),
                            selectedOption = minSilence,
                            onOptionSelected = { minSilence = it },
                            labelForOption = { if (it % 1.0 == 0.0) "${it.toInt()} s" else "$it s" },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Hint("Cuts in the middle of each pause, e.g. between songs or tracks. Noisy recordings need a higher level (-30 or -25 dB); quiet ones a lower level.")
                    }
                }
            }

            OptionsCard {
                Heading("Output format")
                BraunSegmentedControl(
                    options = listOf<AudioConvertFormat?>(null) + AudioConvertFormat.entries,
                    selectedOption = format,
                    onOptionSelected = { format = it },
                    labelForOption = { it?.label ?: "Keep" },
                    modifier = Modifier.fillMaxWidth()
                )
                Hint(
                    if (format == null) "Keeps the file's own format with no quality loss where it can (otherwise MP3)."
                    else "Encodes to ${format?.label}" + if (format?.lossless == true) " (lossless)." else " at 192 kbps."
                )
            }

            val ready = when (mode) {
                CutJoinMode.JOIN -> files.size >= 2 && files.all(hasSound)
                CutJoinMode.TRIM -> single != null && hasSound(single) && startSec != null && endSec != null && endSec > startSec &&
                    (duration == null || startSec < duration)
                CutJoinMode.SPLIT -> single != null && hasSound(single) && (splitBy == SplitBy.SILENCE || (cutsOk && cuts.isNotEmpty()))
            }
            val label = when (mode) {
                CutJoinMode.JOIN -> "Join ${files.size} files"
                CutJoinMode.TRIM -> "Trim audio"
                CutJoinMode.SPLIT -> if (splitBy == SplitBy.SILENCE) "Split at silences" else "Split into parts"
            }
            val icon = when (mode) {
                CutJoinMode.JOIN -> Icons.Default.QueueMusic
                CutJoinMode.TRIM -> Icons.Default.ContentCut
                CutJoinMode.SPLIT -> Icons.Default.CallSplit
            }
            ApplyButton(label, icon, ready && !busy) {
                val m = mode; val f = format; val list = files.map { Uri.fromFile(it) }
                val s = startSec ?: 0.0; val e = endSec ?: 0.0; val c = cuts.filterNotNull()
                val by = splitBy; val db = noiseDb; val min = minSilence
                ToolJobs.launch(context, JOB_KEY, "Audio Cut & Join") { appContext ->
                    processState = ProcessState.Processing(0f, "Starting...")
                    val progress = { p: Float, msg: String -> processState = ProcessState.Processing(p, msg) }
                    val result: Result<Pair<File, String>> = when (m) {
                        CutJoinMode.TRIM -> DesktopAudioTools.trimAudio(appContext, list.first(), s, e, f, progress).map { it to "Trimmed!" }
                        CutJoinMode.JOIN -> DesktopAudioTools.joinAudio(appContext, list, f, progress).map { (file, how) ->
                            file to if (how == JoinMode.LOSSLESS) "Joined with no quality loss!" else "Joined!"
                        }
                        CutJoinMode.SPLIT -> (
                            if (by == SplitBy.SILENCE) DesktopAudioTools.splitAudioAtSilence(appContext, list.first(), db, min, f, progress)
                            else DesktopAudioTools.splitAudioAtTimes(appContext, list.first(), c, f, progress)
                            ).map { it.zip to "Split into ${it.parts} parts (ZIP)!" }
                    }
                    result.fold(
                        onSuccess = { (file, message) -> processState = ProcessState.Success(file, message) },
                        onFailure = { processState = ProcessState.Error(it.localizedMessage ?: "Couldn't process the audio") }
                    )
                }
            }

            ProcessStateView(state = processState, accentColor = AccentVideo)
            (processState as? ProcessState.Success)?.let { success ->
                val mime = FileUtils.mimeForFile(success.outputFile)
                val suffix = when (mode) { CutJoinMode.TRIM -> "_trimmed"; CutJoinMode.JOIN -> "_joined"; CutJoinMode.SPLIT -> "_parts" }
                ResultCard(
                    outputFile = success.outputFile,
                    originalSize = if (mode == CutJoinMode.JOIN) files.sumOf { it.length() } else single?.length(),
                    message = success.message,
                    saveMimeType = mime,
                    saveName = remember(success.outputFile) { FileUtils.outputName(single?.name, "audio", suffix, success.outputFile) },
                    onShare = { FileUtils.shareFile(context, success.outputFile, mime) }
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
