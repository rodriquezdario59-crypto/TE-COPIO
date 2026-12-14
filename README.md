# TE-COPIO

## Conectar un servidor Gradio

En la app, abre **Ajustes**, pega la URL base del servidor Gradio (sin `/` al final) y guarda. Selecciona **Gradio**, carga o graba la muestra de voz y pulsa **CLONAR VOZ AHORA**. El servidor debe exponer las rutas `/upload` y `/call/clonar` descritas por la API de Gradio. Al terminar, puedes escuchar, guardar o compartir el WAV generado.

Al seleccionar **Motor de Audio del Sistema**, la app crea una instancia nueva de TextToSpeech para cada bloque generado y usa el motor y la voz predeterminados configurados en Android.