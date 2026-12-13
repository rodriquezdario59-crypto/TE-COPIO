package com.tecopio.voicecloner

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayList
import java.util.concurrent.TimeUnit

object VoiceEngine {

    private val client = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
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
    suspend fun cloneVoice(apiKey: String, audioFile: File): String = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) throw Exception("Toca el engranaje arriba y pega tu API Key de Cartesia")

        val mimeType = if (audioFile.name.endsWith(".m4a", ignoreCase = true)) "audio/mp4" else "audio/wav"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("clip", audioFile.name, audioFile.asRequestBody(mimeType.toMediaType()))
            .addFormDataPart("name", "TeCopio_${System.currentTimeMillis()}")
            .addFormDataPart("language", "es")
            .addFormDataPart("mode", "similarity")
            .build()

        val baseUrl = "https://" + "api.cartesia.ai"
        val req = Request.Builder()
            .url("$baseUrl/voices/clone")
            .addHeader("Authorization", "Bearer $cleanKey")
            .addHeader("Cartesia-Version", "2025-04-16")
            .post(body)
            .build()

        client.newCall(req).execute().use { res ->
            val resStr = res.body?.string() ?: ""
            if (!res.isSuccessful) {
                if (res.code == 401) throw Exception("API Key inválida. Revísala en el engranaje.")
                throw Exception("Error clonando (${res.code}): $resStr")
            }
            JSONObject(resStr).getString("id")
        }
    }

    suspend fun generateChunk(
        apiKey: String,
        voiceId: String,
        genText: String
    ): ByteArray = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val jsonBody = JSONObject().apply {
            put("model_id", "sonic-2")
            put("transcript", genText)
            put("language", "es")
            put("voice", JSONObject().apply {
                put("mode", "id")
                put("id", voiceId)
            })
            put("output_format", JSONObject().apply {
                put("container", "wav")
                put("encoding", "pcm_s16le")
                put("sample_rate", 24000)
            })
        }

        val baseUrl = "https://" + "api.cartesia.ai"
        val req = Request.Builder()
            .url("$baseUrl/tts/bytes")
            .addHeader("Authorization", "Bearer $cleanKey")
            .addHeader("Cartesia-Version", "2025-04-16")
            .addHeader("Content-Type", "application/json")
            .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                val err = res.body?.string() ?: ""
                throw Exception("Error generando audio (${res.code}): $err")
            }
            res.body?.bytes() ?: throw Exception("Audio vacío")
        }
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
