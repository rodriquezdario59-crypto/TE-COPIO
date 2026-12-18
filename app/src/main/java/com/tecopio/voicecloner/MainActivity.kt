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
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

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
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            mediaPlaybackRequiresUserGesture = false
        }

        webView.webViewClient = WebViewClient()
        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.loadUrl("file:///android_asset/index.html")
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun sintetizarVoz(texto: String, voz: String, velocidad: String, tono: String) {
            Thread {
                try {
                    val audioBytes = descargarDesdeWorker(texto, voz, velocidad, tono)
                    val base64Audio = Base64.encodeToString(audioBytes, Base64.NO_WRAP)
                    runOnUiThread {
                        webView.evaluateJavascript("onAudioGenerado('$base64Audio')", null)
                    }
                } catch (e: Exception) {
                    val msg = (e.message ?: "Error al conectar con el Worker")
                        .replace("'", "")
                        .replace("\n", " ")
                    runOnUiThread {
                        webView.evaluateJavascript("onAudioError('$msg')", null)
                    }
                }
            }.start()
        }

        @JavascriptInterface
        fun guardarAudio(base64Data: String, nombreArchivo: String) {
            try {
                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, nombreArchivo)
                        put(MediaStore.Downloads.MIME_TYPE, "audio/mpeg")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    uri?.let {
                        contentResolver.openOutputStream(it)?.use { out -> out.write(bytes) }
                    }
                } else {
                    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    val file = File(dir, nombreArchivo)
                    FileOutputStream(file).use { it.write(bytes) }
                }
                runOnUiThread {
                    webView.evaluateJavascript("onGuardadoExito('$nombreArchivo')", null)
                }
            } catch (e: Exception) {
                val msg = (e.message ?: "Error al guardar").replace("'", "")
                runOnUiThread {
                    webView.evaluateJavascript("onAudioError('$msg')", null)
                }
            }
        }

        private fun resolverIpCloudflare(host: String): String {
            return try {
                InetAddress.getByName(host).hostAddress ?: "104.21.32.1"
            } catch (_: Exception) {
                try {
                    val dohUrl = URL("https://1.1.1")
                    val dohConn = dohUrl.openConnection() as HttpsURLConnection
                    dohConn.setRequestProperty("Accept", "application/dns-json")
                    dohConn.connectTimeout = 8000
                    dohConn.readTimeout = 8000
                    val resp = dohConn.inputStream.bufferedReader().use { it.readText() }
                    val answers = JSONObject(resp).optJSONArray("Answer")
                    if (answers != null && answers.length() > 0) {
                        var ip = "104.21.32.1"
                        for (i in 0 until answers.length()) {
                            val item = answers.getJSONObject(i)
                            if (item.optInt("type") == 1) {
                                ip = item.optString("data")
                                break
                            }
                        }
                        ip
                    } else {
                        "104.21.32.1"
                    }
                } catch (_: Exception) {
                    "104.21.32.1"
                }
            }
        }

        private fun descargarDesdeWorker(texto: String, voz: String, rate: String, pitch: String): ByteArray {
            val host = "voces.rodriguezdario59.workers.dev"
            val ip = resolverIpCloudflare(host)
            val url = URL("https://$host/")
            val conn = url.openConnection() as HttpsURLConnection

            val defaultFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            conn.sslSocketFactory = object : SSLSocketFactory() {
                override fun getDefaultCipherSuites() = defaultFactory.defaultCipherSuites
                override fun getSupportedCipherSuites() = defaultFactory.supportedCipherSuites
                override fun createSocket(s: Socket?, h: String?, port: Int, autoClose: Boolean) =
                    defaultFactory.createSocket(s, host, port, autoClose)
                override fun createSocket(h: String?, port: Int) =
                    defaultFactory.createSocket(InetAddress.getByAddress(host, InetAddress.getByName(ip).address), port)
                override fun createSocket(h: String?, port: Int, localHost: InetAddress?, localPort: Int) =
                    defaultFactory.createSocket(InetAddress.getByAddress(host, InetAddress.getByName(ip).address), port, localHost, localPort)
                override fun createSocket(address: InetAddress?, port: Int) =
                    defaultFactory.createSocket(InetAddress.getByAddress(host, InetAddress.getByName(ip).address), port)
                override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int) =
                    defaultFactory.createSocket(InetAddress.getByAddress(host, InetAddress.getByName(ip).address), port, localAddress, localPort)
            }

            conn.requestMethod = "POST"
            conn.setRequestProperty("Host", host)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "*/*")
            conn.setRequestProperty("User-Agent", "StudioVocesAI-Android/1.0")
            conn.connectTimeout = 25000
            conn.readTimeout = 30000
            conn.doOutput = true

            val payload = JSONObject().apply {
                put("text", texto)
                put("texto", texto)
                put("voice", voz)
                put("voz", voz)
                put("rate", rate)
                put("pitch", pitch)
            }

            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val errorBody = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                throw Exception("Worker error $code: $errorBody")
            }

            val contentType = conn.contentType ?: ""
            val rawBytes = conn.inputStream.use { it.readBytes() }

            if (contentType.contains("application/json")) {
                val json = JSONObject(String(rawBytes, Charsets.UTF_8))
                val b64 = json.optString("audio")
                    .ifEmpty { json.optString("audioBase64") }
                    .ifEmpty { json.optString("data") }
                if (b64.isNotEmpty()) {
                    val cleanB64 = b64.substringAfter("base64,")
                    return Base64.decode(cleanB64, Base64.DEFAULT)
                }
            }

            return rawBytes
        }
    }
}
