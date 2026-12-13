package com.tecopio.voicecloner

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayList
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object VoiceEngine {

    private val client = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    fun splitText(text: String, maxLen: Int): ArrayList<String> {
        val clean = text.replace("\n", " ").trim()
        val sentences = clean.split(Regex("(?<=[.!?])\\s+"))
        val chunks = ArrayList<String>()
        var current = StringBuilder()

        for (sentence in sentences) {
            if (sentence.length > maxLen) {
                if (current.isNotEmpty()) {
                    chunks.add(current.toString().trim())
                    current = StringBuilder()
                }
                var idx = 0
                while (idx < sentence.length) {
                    val end = minOf(idx + maxLen, sentence.length)
                    chunks.add(sentence.substring(idx, end).trim())
                    idx = end
                }
            } else if (current.length + sentence.length + 1 <= maxLen) {
                if (current.isNotEmpty()) current.append(" ")
                current.append(sentence)
            } else {
                if (current.isNotEmpty()) chunks.add(current.toString().trim())
                current = StringBuilder(sentence)
            }
        }
        if (current.isNotEmpty()) chunks.add(current.toString().trim())
        val result = ArrayList<String>()
        for (c in chunks) {
            if (c.isNotBlank()) result.add(c)
        }
        return result
    }
    suspend fun generateLocalTtsChunk(
        context: Context,
        genText: String
    ): ByteArray = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val tempWav = File(context.cacheDir, "tts_${System.nanoTime()}.wav")
            var tts: TextToSpeech? = null
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status != TextToSpeech.SUCCESS) {
                    tts?.shutdown()
                    if (cont.isActive) cont.resumeWithException(Exception("No se pudo iniciar el motor de voz del celular"))
                    return@TextToSpeech
                }
                tts?.language = Locale("es", "ES")
                val uttId = "utt_${System.nanoTime()}"
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        val bytes = if (tempWav.exists()) tempWav.readBytes() else ByteArray(0)
                        tempWav.delete()
                        tts?.shutdown()
                        if (cont.isActive) {
                            if (bytes.size > 44) cont.resume(bytes)
                            else cont.resumeWithException(Exception("El motor local generó audio vacío"))
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        tempWav.delete()
                        tts?.shutdown()
                        if (cont.isActive) cont.resumeWithException(Exception("Error en el motor de voz local"))
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        tempWav.delete()
                        tts?.shutdown()
                        if (cont.isActive) cont.resumeWithException(Exception("Error motor local ($errorCode)"))
                    }
                })
                val params = Bundle()
                val res = tts?.synthesizeToFile(genText, params, tempWav, uttId)
                if (res != TextToSpeech.SUCCESS) {
                    tempWav.delete()
                    tts?.shutdown()
                    if (cont.isActive) cont.resumeWithException(Exception("El motor elegido no permite guardar archivo"))
                }
            }
            cont.invokeOnCancellation {
                tts?.stop()
                tts?.shutdown()
                tempWav.delete()
            }
        }
    }

    suspend fun generateFishChunk(
        apiKey: String,
        audioFile: File,
        refText: String,
        genText: String
    ): ByteArray = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) throw Exception("Toca el engranaje arriba y pega tu clave de Fish Audio")

        val audioBase64 = Base64.encodeToString(audioFile.readBytes(), Base64.NO_WRAP)
        val refObj = JSONObject().apply {
            put("audio", audioBase64)
            put("text", refText.trim())
        }
        val jsonBody = JSONObject().apply {
            put("text", genText)
            put("references", JSONArray().put(refObj))
            put("format", "wav")
            put("sample_rate", 24000)
            put("normalize", true)
        }

        val fishUrl = "https://" + "api.fish.audio/v1/tts"
        val req = Request.Builder()
            .url(fishUrl)
            .addHeader("Authorization", "Bearer $cleanKey")
            .addHeader("Content-Type", "application/json")
            .addHeader("model", "s2-pro")
            .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                val err = res.body?.string() ?: ""
                if (res.code == 401) throw Exception("Clave de Fish Audio inválida.")
                if (res.code == 402) throw Exception("Sin créditos en Fish Audio. Usa Motor Celular o Hugging Face.")
                throw Exception("Error Fish Audio (${res.code}): $err")
            }
            res.body?.bytes() ?: throw Exception("Audio vacío de Fish Audio")
        }
    }
    suspend fun generateHfChunk(
        spaceUrl: String,
        hfToken: String,
        audioFile: File,
        refText: String,
        genText: String
    ): ByteArray = withContext(Dispatchers.IO) {
        val cleanBase = spaceUrl.trim().trimEnd('/')
        val cleanToken = hfToken.trim()

        val uploadBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("files", audioFile.name, audioFile.asRequestBody("audio/wav".toMediaType()))
            .build()

        val upBuilder = Request.Builder().url("$cleanBase/gradio_api/upload").post(uploadBody)
        if (cleanToken.isNotEmpty()) upBuilder.addHeader("Authorization", "Bearer $cleanToken")

        val uploadRes = client.newCall(upBuilder.build()).execute()
        val uploadJsonStr = uploadRes.body?.string() ?: throw Exception("Error subiendo audio a HF")
        if (!uploadRes.isSuccessful) throw Exception("Fallo subida HF (${uploadRes.code})")
        val uploadedPath = JSONArray(uploadJsonStr).getString(0)

        val fileObj = JSONObject().apply {
            put("path", uploadedPath)
            put("meta", JSONObject().put("_type", "gradio.FileData"))
        }
        val dataArray = JSONArray().apply {
            put(fileObj)
            put(refText)
            put(genText)
            put(true)
            put(0.15)
            put(32)
            put(1.0)
        }
        val payload = JSONObject().put("data", dataArray).toString()

        val callBuilder = Request.Builder()
            .url("$cleanBase/gradio_api/call/basic_tts")
            .post(payload.toRequestBody("application/json".toMediaType()))
        if (cleanToken.isNotEmpty()) callBuilder.addHeader("Authorization", "Bearer $cleanToken")

        val callRes = client.newCall(callBuilder.build()).execute()
        val callBody = callRes.body?.string() ?: throw Exception("Sin respuesta de HF")
        if (!callRes.isSuccessful) throw Exception("Servidor HF ocupado (${callRes.code}). Prueba Motor Celular.")
        val eventId = JSONObject(callBody).getString("event_id")

        val resBuilder = Request.Builder().url("$cleanBase/gradio_api/call/basic_tts/$eventId").get()
        if (cleanToken.isNotEmpty()) resBuilder.addHeader("Authorization", "Bearer $cleanToken")
        val sseText = client.newCall(resBuilder.build()).execute().body?.string() ?: throw Exception("Error leyendo audio HF")

        val dataLine = sseText.lines().lastOrNull { it.startsWith("data: ") }
            ?: throw Exception("El servidor HF tardó demasiado. Prueba Motor Celular.")
        val jsonResult = JSONArray(dataLine.removePrefix("data: ").trim())
        val outAudioObj = jsonResult.getJSONObject(0)
        val downloadUrl = if (outAudioObj.has("url") && !outAudioObj.isNull("url")) {
            outAudioObj.getString("url")
        } else {
            "$cleanBase/gradio_api/file=${outAudioObj.getString("path")}"
        }

        val dlBuilder = Request.Builder().url(downloadUrl).get()
        if (cleanToken.isNotEmpty()) dlBuilder.addHeader("Authorization", "Bearer $cleanToken")
        client.newCall(dlBuilder.build()).execute().body?.bytes() ?: throw Exception("Audio vacío")
    }

    fun mergeWavs(context: Context, wavParts: ArrayList<ByteArray>): File {
        val outFile = File(context.cacheDir, "TE_COPIO_${System.currentTimeMillis()}.wav")
        if (wavParts.size == 1) {
            outFile.writeBytes(wavParts[0])
            return outFile
        }
        val pcmStream = ByteArrayOutputStream()
        var sampleRate = 24000
        var numChannels: Short = 1
        var bitsPerSample: Short = 16
        for (i in wavParts.indices) {
            val wav = wavParts[i]
            if (wav.size <= 44) continue
            if (i == 0) {
                val header = ByteBuffer.wrap(wav, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
                numChannels = header.getShort(22)
                sampleRate = header.getInt(24)
                bitsPerSample = header.getShort(34)
            }
            val dataPos = findDataOffset(wav)
            if (dataPos > 0 && dataPos < wav.size) {
                pcmStream.write(wav, dataPos, wav.size - dataPos)
            }
        }
        val pcmData = pcmStream.toByteArray()
        val byteRate = sampleRate * numChannels * (bitsPerSample / 8)
        val blockAlign = (numChannels * (bitsPerSample / 8)).toShort()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + pcmData.size)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(numChannels)
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(bitsPerSample)
            put("data".toByteArray())
            putInt(pcmData.size)
        }
        FileOutputStream(outFile).use { fos ->
            fos.write(header.array())
            fos.write(pcmData)
        }
        return outFile
    }

    private fun findDataOffset(wav: ByteArray): Int {
        for (i in 12 until wav.size - 8) {
            if (wav[i] == 'd'.code.toByte() && wav[i + 1] == 'a'.code.toByte() &&
                wav[i + 2] == 't'.code.toByte() && wav[i + 3] == 'a'.code.toByte()
            ) return i + 8
        }
        return 44
    }

    fun saveToDownloads(context: Context, sourceFile: File) {
        val fileName = "TE_COPIO_${System.currentTimeMillis()}.wav"
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                uri?.let {
                    context.contentResolver.openOutputStream(it)?.use { out ->
                        sourceFile.inputStream().use { input -> input.copyTo(out) }
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                val dest = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), fileName)
                sourceFile.copyTo(dest, overwrite = true)
            }
            Toast.makeText(context, "Guardado en Descargas: $fileName", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Error guardando: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
