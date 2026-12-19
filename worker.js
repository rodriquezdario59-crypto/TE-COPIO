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

    const text = url.searchParams.get("text") || "Hola, prueba de voz neuronal en español funcionando perfectamente.";
    const voice = (url.searchParams.get("voice") || "alvaro").toLowerCase();

    // Mapear nombres o voces de mujer y hombre a las 10 voces nativas de aura-2-es
    let speaker = "alvaro";
    if (/celeste|colombia|salome|camila|andrea/i.test(voice)) speaker = "celeste";
    else if (/estrella|mexico|dalia|paloma|sabina/i.test(voice)) speaker = "estrella";
    else if (/carina|elvira|helena|laura|nuria/i.test(voice)) speaker = "carina";
    else if (/diana|elena|valeria|isabella|lucia/i.test(voice)) speaker = "diana";
    else if (/selena|sofia|ximena|abril|catalina|mujer|female/i.test(voice)) speaker = "selena";
    else if (/nestor|jorge|pablo|carlos/i.test(voice)) speaker = "nestor";
    else if (/javier|diego|mateo|sebastian/i.test(voice)) speaker = "javier";
    else if (/aquila|luis|miguel|alejandro/i.test(voice)) speaker = "aquila";
    else if (/sirio|gonzalo|tomas|fernando/i.test(voice)) speaker = "sirio";

    // Motor opcional Inworld TTS 2. Aura-2 permanece como motor predeterminado.
    const engine = (url.searchParams.get("engine") || "aura").toLowerCase();
    if (engine === "inworld") {
      try {
        if (!text || text.length > 1900) {
          return new Response("Inworld admite hasta 1.900 caracteres por solicitud.", {
            status: 400,
            headers: { "Access-Control-Allow-Origin": "*" },
          });
        }

        const allowedVoices = new Set([
          "Dennis", "Ashley", "Sarah", "Theodore", "Olivia", "Luna",
          "Callum", "Evelyn", "Hana", "James", "Mia", "Sebastian",
          "Amina", "Nadia", "Elliot", "Victoria"
        ]);
        const requestedVoice = url.searchParams.get("voice_id") || "Dennis";
        const voiceId = allowedVoices.has(requestedVoice) ? requestedVoice : "Dennis";
        const style = (url.searchParams.get("style") || "natural").toLowerCase();
        const directions = {
          natural: "",
          sad: "[say sadly with deliberate pauses in a low voice] ",
          whisper: "[whisper in a hushed style] ",
          narrator: "[speak like a thoughtful audiobook narrator with clear articulation and measured pacing] ",
          announcer: "[speak like a confident professional announcer with clear articulation and a strong projecting voice] ",
          excited: "[speak with excitement and energetic delivery] ",
          calm: "[speak calmly and warmly with gentle pacing] "
        };
        const speedRaw = Number(url.searchParams.get("rate") || "1");
        const speakingRate = Number.isFinite(speedRaw)
          ? Math.min(1.3, Math.max(0.75, speedRaw))
          : 1;

        const generated = await env.AI.run("inworld/tts-2", {
          output_format: "mp3",
          temperature: 1,
          text: (directions[style] || "") + text,
          timestamp_type: "none",
          voice_id: voiceId,
          speaking_rate: speakingRate
        });

        const audioUrl = generated && generated.result && generated.result.audio;
        if (!audioUrl || typeof audioUrl !== "string") {
          throw new Error("Inworld no devolvió una dirección de audio válida.");
        }

        const audioResponse = await fetch(audioUrl);
        if (!audioResponse.ok) {
          throw new Error("No se pudo recuperar el MP3 generado por Inworld.");
        }

        return new Response(audioResponse.body, {
          headers: {
            "Content-Type": "audio/mpeg",
            "Access-Control-Allow-Origin": "*",
            "Cache-Control": "no-store"
          }
        });
      } catch (err) {
        return new Response("Error Inworld: " + (err.message || "fallo desconocido"), {
          status: 502,
          headers: { "Access-Control-Allow-Origin": "*" }
        });
      }
    }

    try {
      const audioStream = await env.AI.run("@cf/deepgram/aura-2-es", {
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
