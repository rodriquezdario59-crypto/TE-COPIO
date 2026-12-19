
package com.tecopio.voicecloner

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class MainActivity : Activity() {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true

            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = true

            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = true

            mixedContentMode =
                WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

            mediaPlaybackRequiresUserGesture = false
        }

        webView.webViewClient = WebViewClient()

        webView.addJavascriptInterface(
            AndroidBridge(),
            "AndroidBridge"
        )

        webView.loadUrl("file:///android_asset/index.html")
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun sintetizarVoz(
            texto: String,
            voz: String,
            velocidad: String,
            tono: String
        ) {
            Thread {
                try {
                    val audioBytes = conectarWorker(
                        texto,
                        voz,
                        velocidad,
                        tono
                    )

                    if (audioBytes.isEmpty()) {
                        throw Exception(
                            "El audio recibido está vacío"
                        )
                    }

                    val base64Audio =
                        Base64.encodeToString(
                            audioBytes,
                            Base64.NO_WRAP
                        )

                    runOnUiThread {
                        webView.evaluateJavascript(
                            "onAudioGenerado(${JSONObject.quote(base64Audio)})",
                            null
                        )
                    }

                } catch (e: Exception) {

                    val detalle =
                        e.message ?: e.javaClass.simpleName

                    runOnUiThread {
                        webView.evaluateJavascript(
                            "onAudioError(${JSONObject.quote("Error neuronal: $detalle")})",
                            null
                        )
                    }
                }
            }.start()
        }

        // Entrada separada para Inworld: no altera la ruta Aura-2 existente.
        @JavascriptInterface
        fun sintetizarVozInworld(
            texto: String,
            voz: String,
            estilo: String,
            velocidad: String
        ) {
            Thread {
                try {
                    val audioBytes = conectarWorkerInworld(
                        texto,
                        voz,
                        estilo,
                        velocidad
                    )
                    if (audioBytes.isEmpty()) {
                        throw Exception("El audio recibido está vacío")
                    }
                    val base64Audio = Base64.encodeToString(
                        audioBytes,
                        Base64.NO_WRAP
                    )
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "onAudioGenerado(${JSONObject.quote(base64Audio)})",
                            null
                        )
                    }
                } catch (e: Exception) {
                    val detalle = e.message ?: e.javaClass.simpleName
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "onAudioError(${JSONObject.quote("Error Inworld: $detalle")})",
                            null
                        )
                    }
                }
            }.start()
        }

        private fun conectarWorkerInworld(
            texto: String,
            voz: String,
            estilo: String,
            velocidad: String
        ): ByteArray {
            if (texto.isBlank()) throw Exception("El texto está vacío")
            if (texto.length > 1900) {
                throw Exception("Inworld admite hasta 1.900 caracteres por generación.")
            }

            val host = "voces.rodriquezdario59.workers.dev"
            val params = listOf(
                "engine" to "inworld",
                "text" to texto,
                "voice_id" to voz,
                "style" to estilo,
                "rate" to velocidad
            ).joinToString("&") {
                URLEncoder.encode(it.first, "UTF-8") + "=" +
                    URLEncoder.encode(it.second, "UTF-8")
            }

            val conn = URL("https://$host/?$params").openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "GET"
                conn.connectTimeout = 15000
                conn.readTimeout = 90000
                conn.setRequestProperty("Accept", "audio/mpeg, text/plain")
                val codigo = conn.responseCode
                if (codigo !in 200..299) {
                    val detalle = leerMensajeError(conn)
                    throw Exception("Cloudflare HTTP $codigo: $detalle")
                }
                val tipo = conn.contentType ?: ""
                val audio = conn.inputStream.use { it.readBytes() }
                if (audio.isEmpty()) throw Exception("Inworld devolvió audio vacío")
                if (!tipo.contains("audio", ignoreCase = true)) {
                    throw Exception(String(audio, Charsets.UTF_8).take(400))
                }
                return audio
            } finally {
                conn.disconnect()
            }
        }

        @JavascriptInterface
        fun guardarAudio(
            base64Data: String,
            nombreArchivo: String
        ) {
            try {
                val bytes = Base64.decode(
                    base64Data,
                    Base64.DEFAULT
                )

                if (bytes.isEmpty()) {
                    throw Exception("No hay audio para guardar")
                }

                val nombreSeguro =
                    nombreArchivo
                        .replace("/", "_")
                        .replace("\\", "_")
                        .let {
                            if (it.endsWith(".mp3", true)) it
                            else "$it.mp3"
                        }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {

                    val values = ContentValues().apply {
                        put(
                            MediaStore.Downloads.DISPLAY_NAME,
                            nombreSeguro
                        )

                        put(
                            MediaStore.Downloads.MIME_TYPE,
                            "audio/mpeg"
                        )

                        put(
                            MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS
                        )
                    }

                    val uri = contentResolver.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        values
                    ) ?: throw Exception(
                        "No se pudo crear el archivo"
                    )

                    contentResolver.openOutputStream(uri)?.use {
                        it.write(bytes)
                    } ?: throw Exception(
                        "No se pudo escribir el archivo"
                    )

                } else {

                    val dir =
                        Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS
                        )

                    if (!dir.exists()) {
                        dir.mkdirs()
                    }

                    val file = File(dir, nombreSeguro)

                    FileOutputStream(file).use {
                        it.write(bytes)
                    }
                }

                runOnUiThread {
                    webView.evaluateJavascript(
                        "onGuardadoExito(${JSONObject.quote(nombreSeguro)})",
                        null
                    )
                }

            } catch (e: Exception) {

                val msg =
                    e.message ?: "Error al guardar el audio"

                runOnUiThread {
                    webView.evaluateJavascript(
                        "onAudioError(${JSONObject.quote(msg)})",
                        null
                    )
                }
            }
        }

        private fun conectarWorker(
            texto: String,
            voz: String,
            rate: String,
            pitch: String
        ): ByteArray {

            val host =
                "voces.rodriquezdario59.workers.dev"

            if (texto.isBlank()) {
                throw Exception("El texto está vacío")
            }

            val textoCodificado =
                URLEncoder.encode(texto, "UTF-8")

            val vozCodificada =
                URLEncoder.encode(voz, "UTF-8")

            val direccion =
                "https://$host/?text=$textoCodificado&voice=$vozCodificada"

            val conn =
                URL(direccion).openConnection()
                    as HttpURLConnection

            try {
                conn.requestMethod = "GET"

                conn.connectTimeout = 15000
                conn.readTimeout = 60000

                conn.setRequestProperty(
                    "Accept",
                    "audio/mpeg, application/json"
                )

                conn.setRequestProperty(
                    "User-Agent",
                    "MyVocesPro/1.0"
                )

                val codigo = conn.responseCode

                if (codigo !in 200..299) {
                    val detalle = leerMensajeError(conn)

                    throw Exception(
                        "Cloudflare HTTP $codigo: $detalle"
                    )
                }

                val tipo =
                    conn.contentType ?: ""

                val audio = conn.inputStream.use {
                    it.readBytes()
                }

                if (audio.isEmpty()) {
                    throw Exception(
                        "Cloudflare devolvió audio vacío"
                    )
                }

                if (
                    tipo.contains(
                        "application/json",
                        ignoreCase = true
                    )
                ) {
                    val json = JSONObject(
                        String(audio, Charsets.UTF_8)
                    )

                    throw Exception(
                        json.optString(
                            "error",
                            "El servidor no generó audio"
                        )
                    )
                }

                if (
                    tipo.contains(
                        "text/html",
                        ignoreCase = true
                    )
                ) {
                    throw Exception(
                        "El servidor devolvió HTML en lugar de audio"
                    )
                }

                return audio

            } finally {
                conn.disconnect()
            }
        }

        private fun leerMensajeError(
            conn: HttpURLConnection
        ): String {

            return try {
                val stream =
                    conn.errorStream ?: conn.inputStream

                stream.bufferedReader().use {
                    it.readText().take(500)
                }

            } catch (e: Exception) {
                e.message ?: "Error desconocido del servidor"
            }
        }
    }
}
