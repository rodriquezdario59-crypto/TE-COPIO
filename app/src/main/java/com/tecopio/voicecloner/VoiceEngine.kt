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
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayList
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object VoiceEngine {

    private val client = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(240, TimeUnit.SECONDS)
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
        genText: String,
        engineName: String? = null
    ): ByteArray = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val tempWav = File(context.cacheDir, "tts_${System.nanoTime()}.wav")
            var tts: TextToSpeech? = null
            val onInitialized: (Int) -> Unit = { status ->
                if (status != TextToSpeech.SUCCESS) {
                    tts?.shutdown()
                    if (cont.isActive) cont.resumeWithException(Exception("No se pudo iniciar el motor de voz del celular"))
                } else {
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
            }
            tts = if (engineName.isNullOrBlank()) {
                TextToSpeech(context.applicationContext, onInitialized)
            } else {
                TextToSpeech(context.applicationContext, onInitialized, engineName)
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

        val req = Request.Builder()
            .url("https://fish.audio")
            .addHeader("Authorization", "Bearer $cleanKey")
            .addHeader("Content-Type", "application/json")
            .addHeader("model", "speech-1.5")
            .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                val err = res.body?.string() ?: ""
                if (res.code == 401) throw Exception("Clave de Fish Audio inválida.")
                if (res.code == 402) throw Exception("Sin créditos en Fish Audio. Usa Hugging Face o Gradio.")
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

        val uploadedPath = client.newCall(upBuilder.build()).execute().use { uploadRes ->
            val uploadJsonStr = uploadRes.body?.string() ?: throw Exception("Error subiendo audio a HF")
            if (!uploadRes.isSuccessful) throw Exception("Fallo subida HF (${uploadRes.code}): $uploadJsonStr")
            JSONArray(uploadJsonStr).getString(0)
        }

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

        val eventId = client.newCall(callBuilder.build()).execute().use { callRes ->
            val callBody = callRes.body?.string() ?: throw Exception("Sin respuesta de HF")
            if (!callRes.isSuccessful) throw Exception("Servidor HF rechazó (${callRes.code}): $callBody")
            JSONObject(callBody).getString("event_id")
        }

        val resBuilder = Request.Builder().url("$cleanBase/gradio_api/call/basic_tts/$eventId").get()
        if (cleanToken.isNotEmpty()) resBuilder.addHeader("Authorization", "Bearer $cleanToken")
        val sseText = client.newCall(resBuilder.build()).execute().use { res ->
            res.body?.string() ?: throw Exception("Error leyendo audio HF")
        }

        val resultData = parseGradioEvent(sseText)
