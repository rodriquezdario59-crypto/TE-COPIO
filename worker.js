export default {
  async fetch(request, env) {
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

    const text = url.searchParams.get("text") || "Hola, prueba de voz neuronal funcionando en Cloudflare.";
    const voice = url.searchParams.get("voice") || "es-ES-AlvaroNeural";

    const isFemale = /Elvira|Dalia|Elena|Salome|Paloma|Camila|Andrea|Sabina|Helena|Laura|Mia|Nuria|Triana|Vera|Ximena|Abril|Catalina|Isabella|Lucia|Sofía|Sofia|Valeria|Mujer|Female/i.test(voice);
    const speaker = isFemale ? "luna" : "orion";

    try {
      const audioStream = await env.AI.run("@cf/deepgram/aura-1", {
        text: text,
        speaker: speaker,
      });

      return new Response(audioStream, {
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
