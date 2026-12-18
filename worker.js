export default {
  async fetch(request) {
    const url = new URL(request.url);

    if (request.method === "OPTIONS") {
      return new Response(null, {
        headers: {
          "Access-Control-Allow-Origin": "*",
          "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
          "Access-Control-Allow-Headers": "Content-Type",
        },
      });
    }

    const text = url.searchParams.get("text") || "Hola, prueba de voz neuronal funcionando correctamente.";
    const voice = url.searchParams.get("voice") || "es-ES-AlvaroNeural";
    const rate = url.searchParams.get("rate") || "+0%";
    const pitch = url.searchParams.get("pitch") || "+0Hz";

    try {
      const audioBuffer = await synthesizeEdgeTTS(text, voice, rate, pitch);
      return new Response(audioBuffer, {
        headers: {
          "Content-Type": "audio/mpeg",
          "Access-Control-Allow-Origin": "*",
        },
      });
    } catch (err) {
      return new Response("Detalle del fallo: " + err.message, {
        status: 500,
        headers: { "Access-Control-Allow-Origin": "*" },
      });
    }
  },
};

async function sha256Hex(str) {
  const data = new TextEncoder().encode(str);
  const hashBuffer = await crypto.subtle.digest("SHA-256", data);
  return Array.from(new Uint8Array(hashBuffer))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("")
    .toUpperCase();
}

async function generateSecMsGecV2() {
  const ticks = BigInt(Math.floor(Date.now() / 1000) + 11644473600) * 10000000n;
  const roundedTicks = ticks - (ticks % 3000000000n);
  const token = "6A5AA1D4EAFF4E9FB37E23D68491D6F4";
  const prefix = (await sha256Hex(`${roundedTicks}`)).slice(0, 16);
  const hash = await sha256Hex(`${roundedTicks}${token}`);
  return `${prefix}-${hash}`;
}

async function synthesizeEdgeTTS(text, voice, rate, pitch) {
  const secMsGec = await generateSecMsGecV2();
  const connectionId = crypto.randomUUID().replace(/-/g, "");
  const token = "6A5AA1D4EAFF4E9FB37E23D68491D6F4";
  const host = "https://msedgeservices.com";
  const path = "/tts/cognitiveservices/websocket/v1";
  const query = `?Ocp-Apim-Subscription-Key=${token}&Sec-MS-GEC=${secMsGec}&Sec-MS-GEC-Version=2-155.0.4283.45&ConnectionId=${connectionId}`;
  const wsUrl = "https://" + host + path + query;

  const resp = await fetch(wsUrl, {
    headers: {
      Upgrade: "websocket",
      Origin: "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold",
      "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/155.0.0.0 Safari/537.36 Edg/155.0.4283.45",
      "Accept-Encoding": "gzip, deflate, br",
      "Accept-Language": "es-ES,es;q=0.9,en;q=0.8",
    },
  });

  const ws = resp.webSocket;
  if (!ws) {
    const body = await resp.text().catch(() => "");
    throw new Error(`HTTP ${resp.status} - ${body.slice(0, 120)}`);
  }
  ws.accept();

  const requestId = crypto.randomUUID().replace(/-/g, "");
  const timestamp = new Date().toISOString();

  const configMsg =
    `X-Timestamp:${timestamp}\r\n` +
    `Content-Type:application/json; charset=utf-8\r\n` +
    `Path:speech.config\r\n\r\n` +
    `{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}`;

  const cleanText = text.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
  const ssmlMsg =
    `X-RequestId:${requestId}\r\n` +
    `Content-Type:application/ssml+xml\r\n` +
    `X-Timestamp:${timestamp}\r\n` +
    `Path:ssml\r\n\r\n` +
    `<speak version='1.0' xmlns='http://w3.org' xml:lang='es-ES'>` +
    `<voice name='${voice}'><prosody pitch='${pitch}' rate='${rate}'>${cleanText}</prosody></voice></speak>`;

  return new Promise((resolve, reject) => {
    const chunks = [];
    ws.addEventListener("message", (event) => {
      if (typeof event.data === "string") {
        if (event.data.includes("Path:turn.end")) {
          ws.close();
          const totalLen = chunks.reduce((acc, c) => acc + c.byteLength, 0);
          const result = new Uint8Array(totalLen);
          let offset = 0;
          for (const c of chunks) {
            result.set(c, offset);
            offset += c.byteLength;
          }
          resolve(result.buffer);
        }
      } else if (event.data instanceof ArrayBuffer) {
        const view = new DataView(event.data);
        const headerLen = view.getUint16(0);
        const audioData = new Uint8Array(event.data, 2 + headerLen);
        chunks.push(audioData);
      }
    });

    ws.addEventListener("error", () => reject(new Error("Fallo de comunicación WS")));
    ws.send(configMsg);
    ws.send(ssmlMsg);
  });
}
