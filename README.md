# BlakeStickerAudio

App de Android para crear, editar y organizar stickers propios: estáticos, animados y con sonido. Todo ocurre en el
teléfono: la app no pide permiso de Internet, y la compilación falla si alguna librería lo añade.

## Qué hace

| Sección | Contenido |
| --- | --- |
| **Biblioteca** | Stickers y paquetes: buscar, filtrar por tipo, seleccionar varios, duplicar, editar, cambiar nombre, emojis y portada, exportar e importar paquetes (`.bsapack`) y añadirlos a WhatsApp. |
| **Estudio** | Dos modos: sticker estático, y sticker animado o multimedia. |
| **Proyectos** | Se guardan solos, con sus originales. Se pueden duplicar, renombrar, exportar e importar (`.bsaproj`). |
| **Importar** | Galería por fechas, archivos del teléfono y contenido compartido desde otras apps. |
| **Ajustes** | Valores para proyectos nuevos, exportación, galería, almacenamiento, límites de WhatsApp y licencias. |

El editor separa el lienzo, las herramientas y la línea de tiempo. Cada tipo de contenido tiene su color y su dibujo:

- **Violeta**, con miniaturas: imágenes, GIF y video.
- **Rosa**, con forma de onda: sonido.
- **Ámbar**: texto, formas y dibujos.

Al importar un video con sonido, el audio pasa a su propia pista. Los originales se copian sin tocarlos: recortes,
velocidad, fotogramas quitados y fondos eliminados se pueden cambiar o deshacer después.

## Sonido y límites de WhatsApp

La app usa únicamente lo que WhatsApp permite a las apps de stickers (<https://github.com/WhatsApp/stickers>):

| | Límite |
| --- | --- |
| Sticker estático | WebP de 512 × 512, hasta 100 KB |
| Sticker animado | WebP de 512 × 512, hasta 500 KB y 10 s |
| Sonido de un sticker | Hasta 256 KB y 10 s |
| Paquete | De 3 a 30 stickers, todos fijos o todos animados |

- El sonido es el que elijas tú. Viaja en un archivo aparte, junto a la imagen, y suena al tocar el sticker.
- Necesita WhatsApp 2.26.48.10 o superior. En versiones anteriores el paquete se añade sin sonido.
- Un paquete con stickers fijos y animados se añade a WhatsApp en dos partes, porque no admite mezclarlos.
- Para que el sonido se oiga en cualquier app está la exportación **Video con sonido** (MP4). Se envía como video, no
  como sticker, y no tiene transparencia.

## Instalar

Descarga la APK de la [última versión](https://github.com/fabricioqm/BlakeStickerAudio/releases/latest) y ábrela en un
teléfono con Android 11 o superior. Las versiones nuevas se instalan encima y conservan stickers, proyectos y ajustes.

## Compilar

Hace falta Android Studio con el SDK 37 y Java 17 o superior.

```sh
./gradlew :app:assembleRelease             # app/build/outputs/apk/release/BlakeStickerAudio-<versión>.apk
./gradlew :app:assembleDebug               # versión de desarrollo; se instala junto a la otra
./gradlew :app:assembleRelease -Pemulator  # versión final que también arranca en un emulador x86_64
```

La APK se firma con la clave de depuración del equipo que compila (`~/.android/debug.keystore`). Android no permite
actualizar una app firmada con otra clave, así que las versiones publicadas deben compilarse siempre con la misma: guarda
una copia de ese archivo.

### Publicar una actualización

1. Sube el número en [version.properties](version.properties), por ejemplo de `0.1.0` a `0.1.1`.
2. Compila con `./gradlew :app:assembleRelease`. La APK sale con esa versión en el nombre.
3. Publica la APK en Releases, con una etiqueta igual a la versión: `v0.1.1`.

Android solo acepta la actualización si la versión no es menor que la instalada y está firmada con la misma clave. Si
cambia la base de datos (`AppDatabase`), hay que subir su versión y añadir una migración para no perder datos.

## Pruebas

```sh
./gradlew :core:model:test                       # línea de tiempo, límites, WebP, GIF y Ogg Opus
./gradlew :core:media:connectedDebugAndroidTest  # motor: decodificar, componer y exportar (necesita emulador)
./gradlew :app:connectedDebugAndroidTest         # guardado, paquetes y lo que lee WhatsApp (necesita emulador)
```

Las pruebas de `:app` leen los paquetes como lo haría WhatsApp y aplican las reglas de su validador público. No
sustituyen a una prueba con WhatsApp instalado.

### Pendiente de comprobar en un teléfono real

El desarrollo se ha probado en emuladores con Android 14. Falta confirmar:

- Añadir un paquete a WhatsApp y oír el sonido al tocar el sticker, también desde el teléfono de quien lo recibe.
- Los colores de los videos: en el emulador algunos tonos varían un poco respecto al original.
- El rendimiento al quitar el fondo de videos largos.

## Estructura

| Módulo | Contenido |
| --- | --- |
| `:core:model` | Proyecto, línea de tiempo, límites de WhatsApp y formatos WebP, GIF y Ogg. Kotlin puro. |
| `:core:media` | Decodificación, composición, recorte de fondos, audio y exportación. |
| `:core:data` | Proyectos, biblioteca, ajustes, galería y conexión con WhatsApp. |
| `:core:designsystem` | Colores, tipografía y componentes. |
| `:app` | Pantallas, navegación y el proveedor que lee WhatsApp. |

## Licencias de terceros

Los textos están en [licenses](licenses) y en Ajustes, dentro de la app: U²-Net para recortar fondos (Apache 2.0), ONNX
Runtime (MIT), las tipografías Figtree, Anton, Bangers, Bebas Neue, Fredoka y Pacifico (SIL OFL), y AndroidX, Media3,
Kotlin y Coil (Apache 2.0).

BlakeStickerAudio no está afiliada a WhatsApp.
