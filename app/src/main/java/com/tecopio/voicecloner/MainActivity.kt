package com.tecopio.voicecloner

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)    
        val serviceIntent = Intent(this, KeepAliveService::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        startForegroundService(serviceIntent)
    } else {
        startService(serviceIntent)
    }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF38BDF8),
                    background = Color(0xFF0F172A),
                    surface = Color(0xFF1E293B),
                    onBackground = Color(0xFFF8FAFC),
                    onSurface = Color(0xFFF8FAFC)
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    TeCopioApp()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeCopioApp() {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("tecopio_prefs", Context.MODE_PRIVATE) }

    val defaultHfUrl = "https://" + "jpgallegoar-spanish-f5.hf.space"
    var selectedEngine by remember { mutableStateOf(prefs.getString("engine", "LOCAL") ?: "LOCAL") }
    var selectedTtsEngine by remember { mutableStateOf(prefs.getString("tts_engine", null)) }
    var ttsEngines by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var ttsEngineMenuExpanded by remember { mutableStateOf(false) }
    var fishKey by remember { mutableStateOf(prefs.getString("fish_key", "") ?: "") }
    var hfToken by remember { mutableStateOf(prefs.getString("hf_token", "") ?: "") }
    var hfSpaceUrl by remember { mutableStateOf(prefs.getString("hf_url", defaultHfUrl) ?: defaultHfUrl) }
    var gradioUrl by remember { mutableStateOf(prefs.getString("gradio_url", "") ?: "") }

    var showSettings by remember { mutableStateOf(false) }
    var refAudioFile by remember { mutableStateOf(null as File?) }
    var refAudioName by remember { mutableStateOf("Sin muestra seleccionada") }
    var refText by remember { mutableStateOf("") }
    var isRecording by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf(null as MediaRecorder?) }
    var textInput by remember { mutableStateOf("") }
    val maxChars = 8000
    var isGenerating by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("") }
    var progressFraction by remember { mutableFloatStateOf(0f) }
    var generatedAudioFile by remember { mutableStateOf(null as File?) }
    var isPlaying by remember { mutableStateOf(false) }
    var mediaPlayer by remember { mutableStateOf(null as MediaPlayer?) }

    DisposableEffect(context) {
        var active = true
        var tts: TextToSpeech? = null
        tts = TextToSpeech(context.applicationContext) { status ->
            if (active) {
                ttsEngines = if (status == TextToSpeech.SUCCESS) {
                    tts?.engines?.map { engine -> engine.name to engine.label.toString() }.orEmpty()
                } else {
                    emptyList()
                }
            }
            tts?.shutdown()
            tts = null
        }
        onDispose {
            active = false
            tts?.shutdown()
        }
    }

    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            val tempFile = File(context.cacheDir, "ref_${System.currentTimeMillis()}.wav")
            context.contentResolver.openInputStream(it)?.use { input ->
                FileOutputStream(tempFile).use { output -> input.copyTo(output) }
            }
            refAudioFile = tempFile
            refAudioName = "Audio listo (${tempFile.length() / 1024} KB)"
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Toast.makeText(context, "Activa permiso de micrófono", Toast.LENGTH_SHORT).show()
    }

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Claves y Servidores") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = fishKey,
                        onValueChange = { fishKey = it.trim() },
                        label = { Text("API Key de Fish Audio") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = hfToken,
                        onValueChange = { hfToken = it.trim() },
                        label = { Text("Token de Hugging Face (hf_...)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = hfSpaceUrl,
                        onValueChange = { hfSpaceUrl = it.trim() },
                        label = { Text("URL Space Hugging Face") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = gradioUrl,
                        onValueChange = { gradioUrl = it.trim() },
                        label = { Text("URL base de Gradio") },
                        placeholder = { Text("https://gradio.live") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    gradioUrl = gradioUrl.trim().trimEnd('/')
                    prefs.edit()
                        .putString("fish_key", fishKey.trim())
                        .putString("hf_token", hfToken.trim())
                        .putString("hf_url", hfSpaceUrl.trim())
                        .putString("gradio_url", gradioUrl)
                        .apply()
                    showSettings = false
                    Toast.makeText(context, "Configuración guardada", Toast.LENGTH_SHORT).show()
                }) { Text("Guardar") }
            }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column {
                Text("TE COPIO", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF38BDF8))
                Text("4 Motores • Hasta 8,000 caracteres", fontSize = 12.sp, color = Color(0xFF94A3B8))
            }
            IconButton(onClick = { showSettings = true }) {
                Icon(Icons.Default.Settings, contentDescription = "Ajustes", tint = Color(0xFF38BDF8))
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    selectedEngine = "LOCAL"
                    prefs.edit().putString("engine", "LOCAL").apply()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (selectedEngine == "LOCAL") Color(0xFF38BDF8) else Color(0xFF1E293B)
                ),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    "Celular",
                    fontSize = 12.sp,
                    color = if (selectedEngine == "LOCAL") Color.Black else Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
            Button(
                onClick = {
                    selectedEngine = "HF"
                    prefs.edit().putString("engine", "HF").apply()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (selectedEngine == "HF") Color(0xFF38BDF8) else Color(0xFF1E293B)
                ),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    "Hugging Face",
                    fontSize = 12.sp,
                    color = if (selectedEngine == "HF") Color.Black else Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
            Button(
                onClick = {
                    selectedEngine = "FISH"
                    prefs.edit().putString("engine", "FISH").apply()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (selectedEngine == "FISH") Color(0xFF38BDF8) else Color(0xFF1E293B)
                ),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    "Fish Audio",
                    fontSize = 12.sp,
                    color = if (selectedEngine == "FISH") Color.Black else Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Button(
            onClick = {
                selectedEngine = "GRADIO"
                prefs.edit().putString("engine", "GRADIO").apply()
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = if (selectedEngine == "GRADIO") Color(0xFF38BDF8) else Color(0xFF1E293B)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                "Gradio",
                color = if (selectedEngine == "GRADIO") Color.Black else Color.White,
                fontWeight = FontWeight.Bold
            )
        }

        if (selectedEngine == "LOCAL") {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("1. Motor de Voz del Celular (Sin Internet)", fontWeight = FontWeight.Bold)
                    Text(
                        "Usa VoxSherpa TTS, NekoSpeak, Pocket TTS o BookFusion Voice sin internet ni límites.",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8)
                    )
                    OutlinedButton(
                        onClick = { ttsEngineMenuExpanded = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val selectedTtsEngineLabel = ttsEngines.orEmpty().firstOrNull { it.first == selectedTtsEngine }?.second
                            ?: if (selectedTtsEngine == null) "Predeterminado del sistema" else "Motor no disponible"
                        Text("Motor TTS: $selectedTtsEngineLabel")
                    }
                    DropdownMenu(
                        expanded = ttsEngineMenuExpanded,
                        onDismissRequest = { ttsEngineMenuExpanded = false },
                        modifier = Modifier.fillMaxWidth(0.9f)
                    ) {
                        DropdownMenuItem(
                            text = { Text("Predeterminado del sistema") },
                            onClick = {
                                selectedTtsEngine = null
                                prefs.edit().remove("tts_engine").apply()
                                ttsEngineMenuExpanded = false
                            }
                        )
                        ttsEngines.orEmpty().forEach { (engineName, engineLabel) ->
                            DropdownMenuItem(
                                text = { Text(engineLabel) },
                                onClick = {
                                    selectedTtsEngine = engineName
                                    prefs.edit().putString("tts_engine", engineName).apply()
                                    ttsEngineMenuExpanded = false
                                }
                            )
                        }
                    }
                    if (ttsEngines?.isEmpty() == true) {
                        Text(
                            "No se detectaron motores TTS instalados.",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            try {
                                context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
                            } catch (e: Exception) {
                                Toast.makeText(context, "Abre Ajustes > Salida de texto a voz", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Elegir Motor en Ajustes del Celular")
                    }
                }
            }
        } else {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("1. Muestra de Voz (6 a 15 seg)", fontWeight = FontWeight.Bold)
                    Text(refAudioName, fontSize = 13.sp, color = Color(0xFF38BDF8))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                    permLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    return@Button
                                }
                                if (!isRecording) {
                                    val outFile = File(context.cacheDir, "rec_voice.m4a")
                                    val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
                                    rec.setAudioSource(MediaRecorder.AudioSource.MIC)
                                    rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                                    rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                                    rec.setOutputFile(outFile.absolutePath)
                                    rec.prepare()
                                    rec.start()
                                    recorder = rec
                                    refAudioFile = outFile
                                    isRecording = true
                                    refAudioName = "Grabando..."
                                } else {
                                    recorder?.stop()
                                    recorder?.release()
                                    recorder = null
                                    isRecording = false
                                    refAudioName = "Voz grabada lista"
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = if (isRecording) Color(0xFFEF4444) else Color(0xFF38BDF8)),
                            modifier = Modifier.weight(1f)
                        ) { Text(if (isRecording) "Detener" else "Grabar", color = Color.Black, fontWeight = FontWeight.Bold) }
                        OutlinedButton(onClick = { audioPicker.launch("audio/*") }, modifier = Modifier.weight(1f)) { Text("Subir Audio") }
                    }
                    OutlinedTextField(value = refText, onValueChange = { refText = it }, label = { Text("Texto de la muestra (Recomendado)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("2. Texto a Locutar", fontWeight = FontWeight.Bold)
                    Text("${textInput.length} / $maxChars", fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                }
                OutlinedTextField(
                    value = textInput,
                    onValueChange = { if (it.length <= maxChars) textInput = it },
                    placeholder = { Text("Escribe o pega hasta 8,000 caracteres...") },
                    modifier = Modifier.fillMaxWidth().height(200.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = {
                        val clip = clipboardManager.getText()?.text ?: ""
                        if (clip.isNotEmpty()) textInput = (textInput + clip).take(maxChars)
                    }, modifier = Modifier.weight(1f)) { Text("Pegar") }
                    OutlinedButton(onClick = { textInput = "" }, modifier = Modifier.weight(1f)) { Text("Limpiar") }
                }
            }
        }

        Button(
            onClick = {
                val sample = refAudioFile
                if (selectedEngine == "FISH" && fishKey.isBlank()) {
                    showSettings = true
                    Toast.makeText(context, "Pega primero tu clave de Fish Audio", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                if (selectedEngine == "GRADIO" && gradioUrl.isBlank()) {
                    showSettings = true
                    Toast.makeText(context, "Configura primero la URL base de Gradio", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                if (textInput.isBlank()) {
                    Toast.makeText(context, "Escribe primero el texto a locutar", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                if (selectedEngine != "LOCAL" && (sample == null || !sample.exists())) {
                    Toast.makeText(context, "Falta la muestra de voz", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                scope.launch {
                    isGenerating = true
                    generatedAudioFile = null
                    try {
                        if (selectedEngine == "GRADIO") {
                            progressText = "Clonando voz..."
                            progressFraction = 0.1f
                            val audioBytes = VoiceEngine.generateGradioAudio(
                                gradioUrl,
                                sample!!,
                                refText,
                                textInput
                            )
                            generatedAudioFile = File(context.cacheDir, "TE_COPIO_${System.currentTimeMillis()}.wav")
                                .apply { writeBytes(audioBytes) }
                        } else {
                            val chunks = VoiceEngine.splitText(textInput, 320)
                            val wavParts = ArrayList<ByteArray>()
                            for (i in chunks.indices) {
                                progressText = "Procesando bloque ${i + 1} de ${chunks.size}..."
                                progressFraction = i.toFloat() / chunks.size
                                val audioBytes = when (selectedEngine) {
                                    "LOCAL" -> VoiceEngine.generateLocalTtsChunk(context, chunks[i], selectedTtsEngine)
                                    "FISH" -> VoiceEngine.generateFishChunk(fishKey, sample!!, refText, chunks[i])
                                    else -> VoiceEngine.generateHfChunk(hfSpaceUrl, hfToken, sample!!, refText, chunks[i])
                                }
                                wavParts.add(audioBytes)
                            }
                            progressText = "Uniendo audio..."
                            progressFraction = 1f
                            generatedAudioFile = VoiceEngine.mergeWavs(context, wavParts)
                        }
                        progressText = "¡Audio listo!"
                    } catch (e: Exception) {
                        progressText = "Error: ${e.message}"
                    } finally {
                        isGenerating = false
                    }
                }
            },
            enabled = !isGenerating,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8)),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            Text(
                if (isGenerating) "PROCESANDO..." else if (selectedEngine == "LOCAL") "GENERAR AUDIO AHORA" else "CLONAR VOZ AHORA",
                color = Color.Black,
                fontWeight = FontWeight.ExtraBold
            )
        }

        if (isGenerating || progressText.isNotEmpty()) {
            if (isGenerating) LinearProgressIndicator(progress = { progressFraction }, modifier = Modifier.fillMaxWidth())
            Text(progressText, fontSize = 13.sp)
        }

        generatedAudioFile?.let { file ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("3. Resultado Final", fontWeight = FontWeight.Bold, color = Color(0xFF34D399))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = {
                            if (!isPlaying) {
                                mediaPlayer?.release()
                                mediaPlayer = MediaPlayer().apply {
                                    setDataSource(file.absolutePath)
                                    prepare()
                                    setOnCompletionListener { isPlaying = false }
                                    start()
                                }
                                isPlaying = true
                            } else {
                                mediaPlayer?.pause()
                                isPlaying = false
                            }
                        }, modifier = Modifier.weight(1f)) { Text(if (isPlaying) "Pausar" else "Escuchar") }
                        Button(
                            onClick = { VoiceEngine.saveToDownloads(context, file) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981)),
                            modifier = Modifier.weight(1f)
                        ) { Text("Guardar WAV", color = Color.Black, fontWeight = FontWeight.Bold) }
                        OutlinedButton(
                            onClick = {
                                try {
                                    VoiceEngine.shareAudio(context, file)
                                } catch (e: Exception) {
                                    Toast.makeText(context, "No se pudo compartir el audio: ${e.message}", Toast.LENGTH_LONG).show()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Compartir") }
                    }
                }
            }
        }
    }
}
