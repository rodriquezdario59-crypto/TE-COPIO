package com.tecopio.voicecloner

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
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

    var apiKey by remember { mutableStateOf(prefs.getString("cartesia_key", "") ?: "") }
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
            title = { Text("API Key de Cartesia AI") },
            text = {
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it.trim() },
                    placeholder = { Text("Pega aquí tu clave sk_car_...") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    prefs.edit().putString("cartesia_key", apiKey.trim()).apply()
                    showSettings = false
                    Toast.makeText(context, "API Key guardada", Toast.LENGTH_SHORT).show()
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
                Text("Clonador de Voz IA • 8,000 caracteres", fontSize = 12.sp, color = Color(0xFF94A3B8))
            }
            IconButton(onClick = { showSettings = true }) {
                Icon(Icons.Default.Settings, contentDescription = "Ajustes", tint = Color(0xFF38BDF8))
            }
        }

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
                OutlinedTextField(value = refText, onValueChange = { refText = it }, label = { Text("Texto de la muestra (Opcional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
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
                if (apiKey.isBlank()) {
                    showSettings = true
                    Toast.makeText(context, "Primero pega tu API Key de Cartesia", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                if (sample == null || !sample.exists() || textInput.isBlank()) {
                    Toast.makeText(context, "Falta la muestra de voz o el texto", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                scope.launch {
                    isGenerating = true
                    generatedAudioFile = null
                    try {
                        progressText = "Clonando tu voz en Cartesia..."
                        progressFraction = 0.1f
                        val voiceId = VoiceEngine.cloneVoice(apiKey, sample)

                        val chunks = VoiceEngine.splitText(textInput, 450)
                        val wavParts = ArrayList<ByteArray>()
                        for (i in chunks.indices) {
                            progressText = "Locutando bloque ${i + 1} de ${chunks.size}..."
                            progressFraction = 0.2f + (0.7f * (i.toFloat() / chunks.size))
                            wavParts.add(VoiceEngine.generateChunk(apiKey, voiceId, chunks[i]))
                        }
                        progressText = "Uniendo audio..."
                        progressFraction = 1f
                        generatedAudioFile = VoiceEngine.mergeWavs(context, wavParts)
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
        ) { Text(if (isGenerating) "PROCESANDO..." else "CLONAR VOZ AHORA", color = Color.Black, fontWeight = FontWeight.ExtraBold) }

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
                    }
                }
            }
        }
    }
}
