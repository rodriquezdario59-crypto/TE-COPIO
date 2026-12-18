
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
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
        fun sintetizarVoz(
            texto: String,
            voz: String,
            velocidad: String,
            tono: String
        ) {
            Thread {
                try {
                    val audioBytes = conectarWorker(texto, voz, velocidad, tono)
                    if (audioBytes.isEmpty()) {
                        throw Exception("El audio recibido está vacío")
                    }

                    val base64Audio =
                        Base64.encodeToString(audioBytes, Base64.NO_WRAP)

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
                            "onAudioError(${JSONObject.quote("Error v6: $detalle")})",
                            null
                        )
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
                        put(
                            MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS
                        )
                    }

                    val uri = contentResolver.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        values
                    ) ?: throw Exception("No se pudo crear el archivo")

                    contentResolver.openOutputStream(uri)?.use {
                        it.write(bytes)
                    } ?: throw Exception("No se pudo escribir el archivo")
                } else {
                    val dir = Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS
                    )
                    if (!dir.exists()) dir.mkdirs()

                    val file = File(dir, nombreArchivo)
                    FileOutputStream(file).use {
                        it.write(bytes)
                    }
                }

                runOnUiThread {
                    webView.evaluateJavascript(
                        "onGuardadoExito(${JSONObject.quote(nombreArchivo)})",
                        null
                    )
                }
            } catch (e: Exception) {
                val msg = e.message ?: "Error al guardar"
                runOnUiThread {
                    webView.evaluateJavascript(
                        "onAudioError(${JSONObject.quote(msg)})",
                        null
                    )
                }
            }
        }

        private fun consultarDohPorDominio(
            dominioWorker: String,
            hostDoh: String,
            rutaDoh: String
        ): InetAddress {
            val dominioCodificado =
                URLEncoder.encode(dominioWorker, "UTF-8")

            val urlStr =
                "https://$hostDoh$rutaDoh?name=$dominioCodificado&type=A"

            val conn = URL(urlStr).openConnection() as HttpURLConnection

            try {
                conn.requestMethod = "GET"
                conn.setRequestProperty("Accept", "application/dns-json")
                conn.setRequestProperty("User-Agent", "StudioVocesAI/6.0")
                conn.connectTimeout = 10000
                conn.readTimeout = 10000

                val codigo = conn.responseCode
                if (codigo !in 200..299) {
                    throw Exception("DNS HTTP $codigo en $hostDoh")
                }

                val texto = conn.inputStream.bufferedReader().use {
                    it.readText()
                }

                val json = JSONObject(texto)
                val answers = json.optJSONArray("Answer")
                    ?: throw Exception("Sin respuestas DNS en $hostDoh")

                for (i in 0 until answers.length()) {
                    val item = answers.getJSONObject(i)

                    if (item.optInt("type") == 1) {
                        val ipStr = item.optString("data")
                        val partes = ipStr.split(".")

                        if (partes.size == 4) {
                            val octetos = partes.map { it.toIntOrNull() }

                            if (octetos.all {
                                    it != null && it in 0..255
                                }
                            ) {
                                val bytes = octetos.map {
                                    it!!.toByte()
                                }.toByteArray()

                                return InetAddress.getByAddress(
                                    dominioWorker,
                                    bytes
                                )
                            }
                        }
                    }
                }

                throw Exception("Sin dirección IPv4 para $dominioWorker")
            } finally {
                conn.disconnect()
            }
        }

        private fun obtenerIpWorker(host: String): InetAddress {
            try {
                return InetAddress.getByName(host)
            } catch (_: Exception) {
                // Se intenta con DNS HTTPS si el DNS normal falla.
            }

            try {
                return consultarDohPorDominio(
                    host,
                    "dns.google",
                    "/resolve"
                )
            } catch (_: Exception) {
                // Se prueba el segundo resolutor.
            }

            return consultarDohPorDominio(
                host,
                "dns.alidns.com",
                "/resolve"
            )
        }

        private fun conectarWorker(
            texto: String,
            voz: String,
            rate: String,
            pitch: String
        ): ByteArray {
            val host =
                "voces.rodriguezdario59.workers.dev"

            val inetAddr = obtenerIpWorker(host)

            val payload = JSONObject().apply {
                put("text", texto)
                put("texto", texto)
                put("voice", voz)
                put("voz", voz)
                put("rate", rate)
                put("pitch", pitch)
            }.toString().toByteArray(Charsets.UTF_8)

            val factory =
                SSLSocketFactory.getDefault() as SSLSocketFactory

            val socket = factory.createSocket() as SSLSocket

            try {
                socket.soTimeout = 30000
                socket.connect(
                    InetSocketAddress(inetAddr, 443),
                    15000
                )

                val sslParams = socket.sslParameters
                sslParams.serverNames = listOf(SNIHostName(host))
                socket.sslParameters = sslParams
                socket.startHandshake()

                val cabecera = StringBuilder()
                    .append("POST / HTTP/1.1\r\n")
                    .append("Host: ").append(host).append("\r\n")
                    .append("Content-Type: application/json\r\n")
                    .append("Accept: audio/mpeg, application/json\r\n")
                    .append("User-Agent: StudioVocesAI/6.0\r\n")
                    .append("Content-Length: ").append(payload.size).append("\r\n")
                    .append("Connection: close\r\n\r\n")
                    .toString()
                    .toByteArray(Charsets.UTF_8)

                val out = socket.outputStream
                out.write(cabecera)
                out.write(payload)
                out.flush()

                val input = socket.inputStream
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(4096)

                while (true) {
                    val n = input.read(chunk)
                    if (n == -1) break
                    buffer.write(chunk, 0, n)
                }

                val respuestaCompleta = buffer.toByteArray()
                val finCabecera = buscarFinCabecera(respuestaCompleta)

                if (finCabecera == -1) {
                    throw Exception("Respuesta vacía o inválida del servidor")
                }

                val textoCabecera = String(
                    respuestaCompleta,
                    0,
                    finCabecera,
                    Charsets.UTF_8
                )

                val primeraLinea =
                    textoCabecera.lines().firstOrNull() ?: ""

                val codigoHttp =
                    primeraLinea.split(" ").getOrNull(1)?.toIntOrNull() ?: 0

                var cuerpo = respuestaCompleta.copyOfRange(
                    finCabecera + 4,
                    respuestaCompleta.size
                )

                if (
                    textoCabecera.lowercase()
                        .contains("transfer-encoding: chunked")
                ) {
                    cuerpo = decodificarChunked(cuerpo)
                }

                if (codigoHttp !in 200..299) {
                    val detalleErr =
                        String(cuerpo, Charsets.UTF_8).take(500)

                    throw Exception("HTTP $codigoHttp: $detalleErr")
                }

                if (cuerpo.isEmpty()) {
                    throw Exception("El Worker devolvió 0 bytes de audio")
                }

                if (
                    textoCabecera.lowercase()
                        .contains("application/json")
                ) {
                    val json = JSONObject(
                        String(cuerpo, Charsets.UTF_8)
                    )

                    val b64 = json.optString("audio")
                        .ifEmpty { json.optString("audioBase64") }
                        .ifEmpty { json.optString("data") }

                    if (b64.isNotEmpty()) {
                        return Base64.decode(
                            b64.substringAfter("base64,"),
                            Base64.DEFAULT
                        )
                    }

                    throw Exception(
                        json.optString(
                            "error",
                            "El Worker no devolvió audio"
                        )
                    )
                }

                return cuerpo
            } finally {
                try {
                    socket.close()
                } catch (_: Exception) {
                }
            }
        }

        private fun buscarFinCabecera(data: ByteArray): Int {
            if (data.size < 4) return -1

            for (i in 0..data.size - 4) {
                if (
                    data[i] == 13.toByte() &&
                    data[i + 1] == 10.toByte() &&
                    data[i + 2] == 13.toByte() &&
                    data[i + 3] == 10.toByte()
                ) {
                    return i
                }
            }

            return -1
        }

        private fun decodificarChunked(data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            var pos = 0

            while (pos < data.size) {
                var finLinea = pos

                while (
                    finLinea < data.size - 1 &&
                    !(
                        data[finLinea] == 13.toByte() &&
                        data[finLinea + 1] == 10.toByte()
                    )
                ) {
                    finLinea++
                }

                if (finLinea >= data.size - 1) break

                val hex = String(
                    data,
                    pos,
                    finLinea - pos,
                    Charsets.UTF_8
                ).trim().substringBefore(";")

                val tamano = hex.toIntOrNull(16) ?: break
                if (tamano == 0) break

                val inicio = finLinea + 2
                if (inicio + tamano > data.size) break

                out.write(data, inicio, tamano)
                pos = inicio + tamano + 2
            }

            return out.toByteArray()
        }
    }
}
