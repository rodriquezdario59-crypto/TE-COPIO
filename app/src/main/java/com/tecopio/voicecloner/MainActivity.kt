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
import java.net.InetAddress
import java.net.InetSocketAddress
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
        fun sintetizarVoz(texto: String, voz: String, velocidad: String, tono: String) {
            Thread {
                try {
                    val audioBytes = conectarWorker(texto, voz, velocidad, tono)
                    val base64Audio = Base64.encodeToString(audioBytes, Base64.NO_WRAP)
                    runOnUiThread {
                        webView.evaluateJavascript("onAudioGenerado('$base64Audio')", null)
                    }
                } catch (e: Exception) {
                    val detalle = (e.message ?: e.javaClass.simpleName)
                        .replace("'", "")
                        .replace("\"", "")
                        .replace("\n", " ")
                    runOnUiThread {
                        webView.evaluateJavascript("onAudioError('Error v4: $detalle')", null)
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
        private fun consultarDohHttps(dominio: String, ipDoh: ByteArray, hostSni: String): InetAddress {
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val socket = factory.createSocket() as SSLSocket
            try {
                socket.soTimeout = 10000
                socket.connect(InetSocketAddress(InetAddress.getByAddress(ipDoh), 443), 8000)
                val params = socket.sslParameters
                params.serverNames = listOf(SNIHostName(hostSni))
                socket.sslParameters = params
                socket.startHandshake()

                val req = StringBuilder()
                    .append("GET /dns-query?name=").append(dominio).append("&type=A HTTP/1.1\r\n")
                    .append("Host: ").append(hostSni).append("\r\n")
                    .append("Accept: application/dns-json\r\n")
                    .append("Connection: close\r\n\r\n")
                    .toString()
                    .toByteArray(Charsets.UTF_8)

                socket.outputStream.write(req)
                socket.outputStream.flush()

                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(2048)
                var n: Int
                while (socket.inputStream.read(chunk).also { n = it } != -1) {
                    buf.write(chunk, 0, n)
                }
                val resp = buf.toByteArray()
                val fin = buscarFinCabecera(resp)
                if (fin == -1) throw Exception("DoH sin cabecera")

                val cab = String(resp, 0, fin, Charsets.UTF_8)
                var cuerpo = resp.copyOfRange(fin + 4, resp.size)
                if (cab.lowercase().contains("transfer-encoding: chunked")) {
                    cuerpo = decodificarChunked(cuerpo)
                }

                val json = JSONObject(String(cuerpo, Charsets.UTF_8))
                val answers = json.optJSONArray("Answer") ?: throw Exception("DoH sin Answer")
                for (i in 0 until answers.length()) {
                    val item = answers.getJSONObject(i)
                    if (item.optInt("type") == 1) {
                        val ipStr = item.optString("data")
                        val partes = ipStr.split(".")
                        if (partes.size == 4) {
                            val b = byteArrayOf(
                                partes[0].toInt().toByte(),
                                partes[1].toInt().toByte(),
                                partes[2].toInt().toByte(),
                                partes[3].toInt().toByte()
                            )
                            return InetAddress.getByAddress(dominio, b)
                        }
                    }
                }
                throw Exception("DoH no devolvió IPv4")
            } finally {
                try { socket.close() } catch (_: Exception) {}
            }
        }

        private fun obtenerIpWorker(host: String): InetAddress {
            return try {
                InetAddress.getByName(host)
            } catch (_: Exception) {
                try {
                    consultarDohHttps(host, byteArrayOf(1, 1, 1, 1), "cloudflare-dns.com")
                } catch (_: Exception) {
                    consultarDohHttps(host, byteArrayOf(8, 8, 8, 8), "dns.google")
                }
            }
        }

        private fun conectarWorker(texto: String, voz: String, rate: String, pitch: String): ByteArray {
            val host = "voces" + "." + "rodriguezdario59" + "." + "workers.dev"
            val inetAddr = obtenerIpWorker(host)

            val payload = JSONObject().apply {
                put("text", texto)
                put("texto", texto)
                put("voice", voz)
                put("voz", voz)
                put("rate", rate)
                put("pitch", pitch)
            }.toString().toByteArray(Charsets.UTF_8)

            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val socket = factory.createSocket() as SSLSocket
            try {
                socket.soTimeout = 25000
                socket.connect(InetSocketAddress(inetAddr, 443), 12000)

                val sslParams = socket.sslParameters
                sslParams.serverNames = listOf(SNIHostName(host))
                socket.sslParameters = sslParams
                socket.startHandshake()

                val cabecera = StringBuilder()
                    .append("POST / HTTP/1.1\r\n")
                    .append("Host: ").append(host).append("\r\n")
                    .append("Content-Type: application/json\r\n")
                    .append("Accept: */*\r\n")
                    .append("User-Agent: StudioVocesAI/4.0\r\n")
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
                var n: Int
                while (input.read(chunk).also { n = it } != -1) {
                    buffer.write(chunk, 0, n)
                }
                socket.close()

                val respuestaCompleta = buffer.toByteArray()
                val finCabecera = buscarFinCabecera(respuestaCompleta)
                if (finCabecera == -1) throw Exception("Respuesta vacía del servidor")

                val textoCabecera = String(respuestaCompleta, 0, finCabecera, Charsets.UTF_8)
                val primeraLinea = textoCabecera.lines().firstOrNull() ?: ""
                val codigoHttp = primeraLinea.split(" ").getOrNull(1)?.toIntOrNull() ?: 0

                var cuerpo = respuestaCompleta.copyOfRange(finCabecera + 4, respuestaCompleta.size)
                if (textoCabecera.lowercase().contains("transfer-encoding: chunked")) {
                    cuerpo = decodificarChunked(cuerpo)
                }

                if (codigoHttp !in 200..299) {
                    val detalleErr = String(cuerpo, Charsets.UTF_8).take(100)
                    throw Exception("HTTP $codigoHttp: $detalleErr")
                }

                if (cuerpo.isEmpty()) throw Exception("El Worker devolvió 0 bytes de audio")

                if (textoCabecera.lowercase().contains("application/json")) {
                    val json = JSONObject(String(cuerpo, Charsets.UTF_8))
                    val b64 = json.optString("audio")
                        .ifEmpty { json.optString("audioBase64") }
                        .ifEmpty { json.optString("data") }
                    if (b64.isNotEmpty()) {
                        return Base64.decode(b64.substringAfter("base64,"), Base64.DEFAULT)
                    }
                }

                return cuerpo
            } finally {
                try { socket.close() } catch (_: Exception) {}
            }
        }

        private fun buscarFinCabecera(data: ByteArray): Int {
            for (i in 0..data.size - 4) {
                if (data[i] == 13.toByte() &&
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
                while (finLinea < data.size - 1 &&
                    !(data[finLinea] == 13.toByte() && data[finLinea + 1] == 10.toByte())
                ) {
                    finLinea++
                }
                val hex = String(data, pos, finLinea - pos, Charsets.UTF_8).trim().substringBefore(";")
                val tamano = hex.toIntOrNull(16) ?: break
                if (tamano == 0) break
                val inicio = finLinea + 2
                if (inicio + tamano <= data.size) {
                    out.write(data, inicio, tamano)
                }
                pos = inicio + tamano + 2
            }
            return out.toByteArray()
        }
    }
}
