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
