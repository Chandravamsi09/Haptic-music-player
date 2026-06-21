package com.example

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {

    private val TAG = "MainActivity"
    private var playbackService: PlaybackService? = null
    private var isBound = false

    // Real-time local tracks scanned list
    private val scannedTracks = mutableStateOf<List<Track>>(emptyList())
    
    // Live feedback of FFT frequency magnitudes from Haptic Engine
    private val liveFftData = mutableStateOf(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f))

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? PlaybackService.LocalBinder
            playbackService = binder?.getService()
            isBound = true
            Log.d(TAG, "BOUND to PlaybackService!")

            // Redirect the live audio analysis from haptic engine directly back into Compose
            playbackService?.hapticEngine?.fftDataCallback = { values ->
                if (values.isNotEmpty()) {
                    liveFftData.value = values
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            playbackService?.hapticEngine?.fftDataCallback = null
            playbackService = null
            isBound = false
            Log.d(TAG, "PlaybackService DISCONNECTED")
        }
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val mediaAudioGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions[android.Manifest.permission.READ_MEDIA_AUDIO] == true
        } else {
            permissions[android.Manifest.permission.READ_EXTERNAL_STORAGE] == true
        }
        val recordAudioGranted = permissions[android.Manifest.permission.RECORD_AUDIO] == true

        if (mediaAudioGranted) {
            triggerMusicScan()
        } else {
            Toast.makeText(
                this,
                "Permission Denied. Showing high-fidelity demo streaming tracks.",
                Toast.LENGTH_LONG
            ).show()
        }

        if (!recordAudioGranted) {
            Toast.makeText(
                this,
                "Record Audio Permission needed for physical haptic and visualizer sync.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Fast runtime bind initialization
        try {
            val intent = Intent(this, PlaybackService::class.java)
            startService(intent) // Ensures service lives persistently during tracking
            bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            Log.e(TAG, "Error seeking binding initialization: ${e.message}")
        }

        requestLauncherPermissions()

        setContent {
            MyApplicationTheme {
                MainPlayerScreen(
                    scannedList = scannedTracks.value,
                    liveFft = liveFftData.value,
                    service = playbackService,
                    onScanClick = { requestLauncherPermissions() }
                )
            }
        }
    }

    private fun requestLauncherPermissions() {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                android.Manifest.permission.READ_MEDIA_AUDIO,
                android.Manifest.permission.RECORD_AUDIO,
                android.Manifest.permission.VIBRATE
            )
        } else {
            arrayOf(
                android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.RECORD_AUDIO,
                android.Manifest.permission.VIBRATE
            )
        }
        requestPermissionLauncher.launch(permissions)
    }

    private fun triggerMusicScan() {
        val list = mutableListOf<Track>()
        try {
            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
            val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATA
            )

            val cursor = contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                sortOrder
            )

            cursor?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val durationCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val dataCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)

                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val title = c.getString(titleCol) ?: "Unknown Song"
                    val artist = c.getString(artistCol) ?: "Unknown Artist"
                    val duration = c.getInt(durationCol)
                    val path = c.getString(dataCol) ?: ""

                    list.add(Track(id, title, artist, duration, path, isLocal = true))
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error executing local MediaStore query: ${e.message}", e)
        }
        scannedTracks.value = list
        if (list.isNotEmpty()) {
            Toast.makeText(this, "Scanned ${list.size} music files successfully!", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        try {
            playbackService?.hapticEngine?.fftDataCallback = null
            if (isBound) {
                unbindService(serviceConnection)
                isBound = false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error during lifecycle unbind: ${e.message}")
        }
        super.onDestroy()
    }
}

@Composable
fun MainPlayerScreen(
    scannedList: List<Track>,
    liveFft: FloatArray,
    service: PlaybackService?,
    onScanClick: () -> Unit
) {
    // Dynamic fallback streams configured to test haptic effects instantly out-of-the-box
    val demoTracks = remember {
        listOf(
            Track(9001L, "Euphoric Bass Drops 808", "Retro Helix", 302000, "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-1.mp3", isLocal = false),
            Track(9002L, "Transient Drum Sync Beat", "Deeper Echoes", 423000, "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-2.mp3", isLocal = false),
            Track(9003L, "Futuristic Synth Wave Core", "Aether Drift", 362000, "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-3.mp3", isLocal = false),
            Track(9004L, "Ambient Sub-Bass Lounge", "Chill Spectrum", 502000, "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-4.mp3", isLocal = false)
        )
    }

    val finalTrackList = remember(scannedList) {
        scannedList + demoTracks
    }

    val serviceState = service?.playbackState?.collectAsState()?.value ?: PlaybackState()

    // Frosted Neon Aesthetic Color Palette
    val deepCanvasColor = Color(0xFF0C0C12)
    val glassCardBackground = Color(0xFF1B1B2A).copy(alpha = 0.5f)
    val accentCyan = Color(0xFF00FFF0)
    val neonPinkAccent = Color(0xFFE0115F)
    val electricPurple = Color(0xFF9B51E0)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = deepCanvasColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            // Sleek Header with live status pulse
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "MusicHaptic",
                        fontSize = 28.sp,
                        color = Color.White,
                        style = MaterialTheme.typography.headlineLarge
                    )
                    Text(
                        text = "Real-time haptic & visual resonance",
                        fontSize = 13.sp,
                        color = Color.Gray
                    )
                }

                val activeHaptics = service?.hapticEngine?.isEnabled == true && serviceState.isPlaying
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .background(
                            color = if (activeHaptics) electricPurple.copy(alpha = 0.15f) else Color.DarkGray.copy(alpha = 0.2f),
                            shape = RoundedCornerShape(20.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .border(
                            1.dp,
                            if (activeHaptics) accentCyan.copy(alpha = 0.5f) else Color.Transparent,
                            RoundedCornerShape(20.dp)
                        )
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                color = if (activeHaptics) accentCyan else Color.Red,
                                shape = CircleShape
                            )
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (activeHaptics) "SYNC ACTIVE" else "STANDBY",
                        color = if (activeHaptics) accentCyan else Color.LightGray,
                        fontSize = 9.sp,
                        letterSpacing = 1.2.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Sub-control panel for Scanning and presets configuration
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Track Catalog (${finalTrackList.size})",
                    color = Color.White,
                    fontSize = 14.sp,
                    style = MaterialTheme.typography.titleMedium
                )

                Button(
                    onClick = onScanClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = glassCardBackground,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text("Re-scan Library", fontSize = 11.sp)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Scrollable catalog
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(finalTrackList) { track ->
                        val isPlayingThis = serviceState.currentTrack?.id == track.id
                        val cardBorderColor = if (isPlayingThis) accentCyan else Color.Gray.copy(alpha = 0.1f)
                        
                        Card(
                            onClick = {
                                service?.playTrack(track)
                            },
                            colors = CardDefaults.cardColors(
                                containerColor = if (isPlayingThis) glassCardBackground.copy(alpha = 0.8f) else glassCardBackground
                            ),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, cardBorderColor, RoundedCornerShape(16.dp))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    // Custom visual placeholder to guarantee stability 
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(46.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(
                                                Brush.sweepGradient(
                                                    listOf(
                                                        electricPurple,
                                                        neonPinkAccent,
                                                        accentCyan,
                                                        electricPurple
                                                    )
                                                )
                                            )
                                    ) {
                                        Text(
                                            text = if (track.isLocal) "🗄️" else "🎵",
                                            fontSize = 20.sp
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(14.dp))

                                    Column {
                                        Text(
                                            text = track.title,
                                            color = if (isPlayingThis) accentCyan else Color.White,
                                            fontSize = 15.sp,
                                            maxLines = 1,
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = "${track.artist}  •  ${if (track.isLocal) "Device Audio" else "Online Stream"}",
                                            color = Color.LightGray.copy(alpha = 0.7f),
                                            fontSize = 12.sp,
                                            maxLines = 1
                                        )
                                    }
                                }

                                Text(
                                    text = formatDuration(track.durationMs),
                                    color = Color.LightGray,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Premium Slide-Up dynamic Glassmorphic player sheet
            AnimatedVisibility(visible = serviceState.currentTrack != null) {
                serviceState.currentTrack?.let { current ->
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = Color(0xFF141423).copy(alpha = 0.95f)
                        ),
                        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                1.dp,
                                Brush.verticalGradient(listOf(electricPurple, Color.DarkGray)),
                                RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
                            )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp)
                        ) {
                            Text(
                                text = current.title,
                                color = Color.White,
                                fontSize = 17.sp,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1
                            )
                            Text(
                                text = "Transients synchronizing via high-priority background DSP thread",
                                color = Color.Gray,
                                fontSize = 11.sp,
                                maxLines = 1
                            )

                            // Live canvas visualizer synced to visualizerData
                            Spacer(modifier = Modifier.height(14.dp))
                            AudioSpectrometerVisualizer(liveFft = liveFft)

                            Spacer(modifier = Modifier.height(10.dp))

                            // Playback progress slider track
                            val durationFloat = current.durationMs.toFloat()
                            val progressFloat = serviceState.progressMs.toFloat()
                            var localSliderState by remember(serviceState.progressMs) {
                                mutableStateOf(progressFloat)
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = formatDuration(localSliderState.toInt()),
                                    color = Color.LightGray,
                                    fontSize = 10.sp
                                )
                                Text(
                                    text = formatDuration(current.durationMs),
                                    color = Color.LightGray,
                                    fontSize = 10.sp
                                )
                            }

                            Slider(
                                value = localSliderState,
                                onValueChange = { localSliderState = it },
                                onValueChangeFinished = { service?.seekTo(localSliderState.toInt()) },
                                valueRange = 0f..if (durationFloat > 0f) durationFloat else 1f,
                                colors = SliderDefaults.colors(
                                    thumbColor = accentCyan,
                                    activeTrackColor = accentCyan,
                                    inactiveTrackColor = Color.DarkGray
                                )
                            )

                            // Playback action buttons
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(Color.DarkGray.copy(alpha = 0.3f))
                                        .clickable {
                                            service?.let {
                                                val remaining = serviceState.progressMs - 10000
                                                it.seekTo(if (remaining > 0) remaining else 0)
                                            }
                                        }
                                ) {
                                    Text("⏪", fontSize = 15.sp)
                                }

                                Spacer(modifier = Modifier.width(30.dp))

                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(62.dp)
                                        .clip(CircleShape)
                                        .background(Brush.linearGradient(listOf(accentCyan, electricPurple)))
                                        .clickable {
                                            if (serviceState.isPlaying) {
                                                service?.pauseTrack()
                                            } else {
                                                service?.resumeTrack()
                                            }
                                        }
                                ) {
                                    Text(
                                        text = if (serviceState.isPlaying) "⏸️" else "▶️",
                                        fontSize = 24.sp
                                    )
                                }

                                Spacer(modifier = Modifier.width(30.dp))

                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(Color.DarkGray.copy(alpha = 0.3f))
                                        .clickable {
                                            service?.let {
                                                val target = serviceState.progressMs + 10000
                                                it.seekTo(if (target < current.durationMs) target else current.durationMs)
                                            }
                                        }
                                ) {
                                    Text("⏩", fontSize = 15.sp)
                                }
                            }

                            Spacer(modifier = Modifier.height(18.dp))
                            HorizontalDivider(color = Color.DarkGray.copy(alpha = 0.5f))
                            Spacer(modifier = Modifier.height(14.dp))

                            // Haptic Customizer controls within bottom shelf
                            HapticCustomizerPanel(service = service)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AudioSpectrometerVisualizer(liveFft: FloatArray) {
    val visualizerGradient = Brush.verticalGradient(
        listOf(
            Color(0xFF00FFF0),
            Color(0xFF9B51E0),
            Color(0xFFE0115F)
        )
    )

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(55.dp)
            .background(Color.Black.copy(alpha = 0.3f), shape = RoundedCornerShape(10.dp))
    ) {
        val count = liveFft.size
        val gap = 6.dp.toPx()
        val totalWidth = size.width
        val barWidth = (totalWidth - (count - 1) * gap) / count
        val maxAmp = 120.0f // FFT visualizer factor

        for (i in 0 until count) {
            val amplitude = liveFft[i]
            val normalizedHeight = ((amplitude / maxAmp) * size.height).coerceIn(4.dp.toPx(), size.height)
            
            val x = i * (barWidth + gap)
            val y = size.height - normalizedHeight

            drawRoundRect(
                brush = visualizerGradient,
                topLeft = Offset(x, y),
                size = Size(barWidth, normalizedHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

@Composable
fun HapticCustomizerPanel(service: PlaybackService?) {
    var hapticsOn by remember {
        mutableStateOf(service?.hapticEngine?.isEnabled ?: true)
    }
    var presetSelected by remember {
        mutableStateOf(service?.hapticEngine?.hapticPreset ?: HapticEngine.Preset.DRUM_PUNCH)
    }
    var sensitivity by remember {
        mutableStateOf(service?.hapticEngine?.sensitivityFactor?.toFloat() ?: 1.35f)
    }
    var lockoutSelection by remember {
        mutableStateOf(service?.hapticEngine?.lockoutMs?.toFloat() ?: 100f)
    }

    LaunchedEffect(service) {
        service?.hapticEngine?.let { engine ->
            hapticsOn = engine.isEnabled
            presetSelected = engine.hapticPreset
            sensitivity = engine.sensitivityFactor.toFloat()
            lockoutSelection = engine.lockoutMs.toFloat()
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "HAPTIC sync EMULATOR ENGINE",
                color = Color.LightGray,
                fontSize = 11.sp,
                letterSpacing = 1.sp
            )

            // Tactile engine toggle
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (hapticsOn) Color(0xFF0D5E37) else Color.DarkGray)
                    .clickable {
                        val switched = !hapticsOn
                        hapticsOn = switched
                        service?.hapticEngine?.isEnabled = switched
                    }
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = if (hapticsOn) "Vibrator On" else "Muted",
                    color = Color.White,
                    fontSize = 11.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Preset row selection
        Text(
            text = "Haptic Vibration Preset Profile",
            color = Color.Gray,
            fontSize = 11.sp
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HapticEngine.Preset.values().forEach { preset ->
                val selected = preset == presetSelected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) Color(0xFF9B51E0) else Color.DarkGray.copy(alpha = 0.5f))
                        .border(1.dp, if (selected) Color(0xFF00FFF0) else Color.Transparent, RoundedCornerShape(8.dp))
                        .clickable {
                            presetSelected = preset
                            service?.hapticEngine?.hapticPreset = preset
                        }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = preset.name.replace("_", " "),
                        color = if (selected) Color.White else Color.LightGray,
                        fontSize = 9.sp,
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // DSP Sensitivity control slider
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Onset Peak Sensitivity",
                color = Color.Gray,
                fontSize = 11.sp
            )
            // Sensitivity labels descriptor
            Text(
                text = when {
                    sensitivity <= 1.25f -> "Hyper-Reactive (All elements)"
                    sensitivity <= 1.55f -> "Balanced (Rhythm Beat Onsets)"
                    else -> "Tight Peaks (Heavy Sub Drums only)"
                },
                color = Color(0xFF00FFF0),
                fontSize = 10.sp
            )
        }
        Slider(
            value = sensitivity,
            onValueChange = {
                sensitivity = it
                service?.hapticEngine?.sensitivityFactor = it.toDouble()
            },
            valueRange = 1.1f..1.80f,
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF9B51E0),
                activeTrackColor = Color(0xFF9B51E0)
            )
        )

        // Lockout minimum delay
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Minimum Peak Locking Delay",
                color = Color.Gray,
                fontSize = 11.sp
            )
            Text(
                text = "${lockoutSelection.toInt()} ms",
                color = Color.White,
                fontSize = 10.sp
            )
        }
        Slider(
            value = lockoutSelection,
            onValueChange = {
                lockoutSelection = it
                service?.hapticEngine?.lockoutMs = it.toLong()
            },
            valueRange = 60f..250f,
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFFE0115F),
                activeTrackColor = Color(0xFFE0115F)
            )
        )
    }
}

fun formatDuration(ms: Int): String {
    val sec = (ms / 1000) % 60
    val min = (ms / 1000) / 60
    return String.format("%02d:%02d", min, sec)
}

@Composable
fun Greeting(name: String, modifier: Modifier = Modifier) {
    Text(text = "Hello $name!", modifier = modifier, color = Color.White)
}
