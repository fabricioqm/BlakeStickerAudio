# BlakeStickerAudio

App de Android para crear, editar y organizar stickers propios: estáticos, animados y con sonido. Todo ocurre en el
teléfono: la app no pide permiso de Internet, y la compilación falla si alguna librería lo añade.

## Qué hace

| Sección | Contenido |
| --- | --- |
| **Biblioteca** | Stickers y paquetes: buscar, filtrar por tipo, seleccionar varios, duplicar, editar, cambiar nombre, emojis y portada, exportar e importar paquetes (`.bsapack`) y añadirlos a WhatsApp. |
| **Estudio** | Dos modos: sticker estático, y sticker animado o multimedia. |
| **Proyectos** | Lo que se puede seguir editando, con sus originales. Se pueden duplicar, renombrar, exportar e importar (`.bsaproj`). |
| **Importar** | Galería por fechas, archivos del teléfono y contenido compartido desde otras apps. |
| **Ajustes** | Valores para proyectos nuevos, exportación, galería, almacenamiento, límites de WhatsApp y licencias. |

Los videos, GIF y sonidos se copian tal cual, y de las fotos se guarda una copia limpia (ver [Seguridad](#seguridad)). Editar nunca los cambia: la parte elegida, los recortes, la velocidad, los fotogramas quitados y los fondos
eliminados se pueden cambiar o deshacer después.

Los stickers toman el nombre de su paquete. Desde un paquete, **+** abre la galería: la foto elegida pasa por el editor y
queda guardada en ese paquete.

Al elegir varias imágenes para stickers estáticos, la app pregunta qué hacer con ellas: **Un sticker por imagen**, que los
crea todos de una vez y cada uno se puede editar después, o **Juntarlas en un solo sticker**, que abre el estudio con todas.

Ahí mismo se puede elegir un GIF. **Convertirlo tal cual** lo vuelve sticker animado de una vez: entero, con sus mismos
fotogramas y sin nada que recortar. **Editarlo en el estudio** lo abre como un video. Si el GIF dura más de 10 s, que es el
máximo de WhatsApp, se usan los primeros 10 y la app lo avisa.

Cada fotograma se guarda entero. El formato permite guardar solo el trozo que cambia, pero al mostrar el sticker en pequeño
cada trozo se coloca con su propio redondeo y el dibujo salta un píxel: así vibraban los creados con versiones anteriores a
la 0.6.0. Para arreglar uno, basta con volver a exportarlo.

### Stickers sin terminar

Al salir del estudio sin haber creado el sticker, la app pregunta qué hacer: **Descartar**, que no deja nada guardado,
**Guardar sin terminar**, que lo deja en Proyectos, o **Seguir editando**. Si la app se cierra a mitad, pregunta al volver a
abrirla, así que nada se pierde ni se acumula. En **Proyectos**, los que no tienen sticker llevan la etiqueta «Sin terminar»
y se pueden eliminar todos juntos.

## Elegir la parte de un video

La app no es un editor de video: de cada video se usa un solo rango, por ejemplo del segundo 3 al 4.

- Una barra muestra el video entero. Se arrastran el inicio y el fin, y la imagen enseña el fotograma exacto. Al abrir un
  video largo están elegidos sus primeros 10 s.
- **Mantener pulsado un extremo** amplía la barra a unos 2 s alrededor de ese punto, para afinar en milisegundos. Al
  soltar vuelve a verse entera.
- El sonido del video sigue siempre a la parte elegida. Una canción o una grabación tienen su propia barra, igual.
- Si se añaden varios videos o imágenes van uno detrás de otro, cada uno con su barra.

## Quitar el fondo

Se hace en el teléfono, sin conexión, y solo cuando se pide: **Quitar fondo** abre la imagen tal como está, y el botón
**Quitar el fondo** detecta lo principal, también con fondos complejos. Después se elige cuánto:

- **Fuerza**: cuánto se quita de las zonas dudosas.
- **Borde** y **Suavidad**: mueven el contorno hacia dentro o hacia fuera, y lo difuminan hacia dentro.
- **Solo lo principal**: deja una sola persona u objeto.
- **Varita**, **Borrar** y **Recuperar**: retoques a mano, solo en imágenes. Se conservan al mover los controles.
- **PNG**: guarda la imagen recortada con transparencia.

En un GIF o un video los niveles se eligen sobre el fotograma que se ve y se aplican a todos. El contorno se decide mirando
todos los fotogramas juntos, no uno por uno: lo que está quieto se recorta siempre igual, para que el sticker no vibre. **Devolver el
fondo** lo deja como estaba.

Usa dos modelos: BiRefNet lite, preciso, que necesita alrededor de 1 GB de memoria libre, y U²-Net, rápido. El segundo se
encarga de los videos, de los teléfonos con poca memoria y de las fotos en las que el primero no encuentra nada, como
grupos grandes de personas.

## Bordes

En imágenes, GIF y videos, tengan fondo o no:

- **Desvanecer**: un degradado hacia la transparencia, en todo el borde o solo por un lado. La barra decide cuánto entra.
- **Borde**: el contorno blanco clásico de los stickers, con grosor y color ajustables. Rodea todo lo que se ve, también
  textos y dibujos, y la imagen se encoge lo justo para que no quede cortado. Si un lado está desvanecido, el borde se
  desvanece con él; si lo está todo el contorno, la imagen se funde con el borde.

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

### Nitidez o fluidez

Un sticker animado tiene que caber en 500 KB. Cuando pesa de más, hay que ceder en algo, y eso lo decide **Priorizar la
fluidez**:

- **Apagado** (como siempre): la imagen se mantiene nítida y se quitan fotogramas.
- **Encendido**: se conservan los fotogramas y baja la calidad de la imagen. El contorno transparente también se guarda más
  simple, porque en un sticker recortado ocupa buena parte del archivo.

Está en la pantalla de exportar, al convertir un GIF tal cual y en **Ajustes**, para que quede elegido siempre. El resultado
muestra cuántos fotogramas quedaron y tiene un botón para probar del otro modo. Si ya cabía, los dos dan lo mismo. En
animaciones largas puede hacer falta quitar fotogramas también con la fluidez encendida: acortarlas es lo que más ayuda.

### Actualizar un paquete que ya está en WhatsApp

WhatsApp guarda su propia copia de cada paquete. Al añadir, quitar o editar stickers, la pantalla del paquete avisa de que
WhatsApp tiene la versión anterior y ofrece **Actualizar en WhatsApp**, que vuelve a abrir su confirmación. La app sabe qué
versión tiene porque recuerda lo último que WhatsApp leyó (`WhatsAppCopies`). No hay ninguna forma oficial de quitar un
paquete desde fuera: eso se hace en WhatsApp.

## Instalar

Descarga la APK de la [última versión](https://github.com/fabricioqm/BlakeStickerAudio/releases/latest) y ábrela en un
teléfono con Android 11 o superior. Las versiones nuevas se instalan encima y conservan stickers, proyectos y ajustes: no
hace falta desinstalar la anterior.

## Copia de seguridad y recuperación

Actualizar no borra nada: la versión nueva se instala encima. Al desinstalar una app, en cambio, Android borra lo que hay
dentro. Hay cuatro formas de no perder los stickers:

- **Copia automática**: al salir de la app, si algo cambió, guarda todo en `Descargas/BlakeStickerAudio`, en un archivo
  (`.bsacopia`) que sigue ahí aunque se desinstale. Solo queda la última. Se puede apagar en **Ajustes**. Está en el mismo
  teléfono: si se pierde o se formatea, se pierde con él.
- **Conservar los datos**: al desinstalar, Android pregunta si se quieren conservar los datos de la app. Si se marca, todo
  sigue ahí al volver a instalarla. Algunos fabricantes no muestran esa opción.
- **Copia donde se elija**: en **Ajustes**, **Guardar una copia ahora** escribe el mismo archivo en Drive, en una computadora
  o en otra carpeta.
- **Desde WhatsApp**: sin copia, **Recuperar mis stickers** abre la carpeta donde WhatsApp guarda los stickers de los chats
  y convierte los que se elijan. Solo vuelve la imagen, sin su sonido ni su proyecto.

Las copias llevan stickers, sonidos, paquetes y proyectos. **Recuperar mis stickers** las restaura: añade lo que falta y no
toca lo que ya está. Los paquetes conservan su identificador, así que son los mismos para WhatsApp y se pueden seguir
actualizando.

## Compilar

Hace falta Android Studio con el SDK 37 y Java 17 o superior.

```sh
./gradlew :app:assembleRelease             # app/build/outputs/apk/release/BlakeStickerAudio-<versión>-prueba.apk
./gradlew :app:assembleDebug               # versión de desarrollo; se instala junto a la otra
./gradlew :app:assembleRelease -Pemulator  # versión optimizada que también arranca en un emulador x86_64
```

Estas APK sirven para probar. La que se instala encima de una versión anterior la genera `firmar.cmd`.

### Publicar una actualización

1. Sube el número en [version.properties](version.properties), por ejemplo de `0.1.0` a `0.1.1`.
2. Ejecuta `.\firmar.cmd` en Windows. Compila, firma y deja la APK en `dist`, con esa versión en el nombre.
3. Publica la APK en Releases, con una etiqueta igual a la versión: `v0.1.1`.

La firma es la que Android Studio crea en cada PC, en `C:\Users\TU_USUARIO\.android\debug.keystore`. Si se cambia de PC o
se formatea, hay que copiar antes ese archivo y ponerlo en el mismo lugar de la nueva.

Android solo acepta la actualización si la versión no es menor que la instalada y lleva la misma firma. Si
cambia la base de datos (`AppDatabase`), hay que subir su versión y añadir una migración para no perder datos.

## Seguridad

- La app no pide permiso de Internet, y la compilación falla si alguna librería lo añade.
- Los paquetes solo se entregan a WhatsApp y a WhatsApp Business: se comprueba qué app los pide.
- Los paquetes y proyectos que llegan de fuera se tratan como desconocidos. Se revisan nombres, tamaños y valores antes de
  guardarlos, y se descartan enteros si algo no encaja. Los que abre otra app piden confirmación.
- Cada archivo se identifica por su contenido, no por su nombre: programas y documentos disfrazados se rechazan.
- Las fotos y los WebP los abre un proceso aislado (`PictureReaderService`), sin permisos, sin red y sin acceso a los archivos
  de la app. De él solo salen píxeles, con los que se escribe una copia limpia de cada foto: sin datos escondidos ni ubicación. Si un
  archivo lo bloquea o lo hace caer, se descarta. Los videos, los sonidos y las fotos HEIC/AVIF los abre Android en sus
  propios servicios, separados de la app.
- Los stickers de un paquete importado se prueban enteros en ese proceso, pero se guardan como llegan: rehacerlos los
  estropearía. Nada de esto es un antivirus: conviene tener Android actualizado.
- La versión de Gradle se descarga comprobando su huella (`distributionSha256Sum`). Al cambiar de versión hay que cambiar
  las dos.

## Pruebas

```sh
./gradlew :core:model:test                       # rangos, línea de tiempo, límites, formatos y proyectos de fuera
./gradlew :core:media:connectedDebugAndroidTest  # motor: decodificar, componer y exportar (necesita emulador)
./gradlew :core:media:testDebugUnitTest           # controles del recorte de fondos y archivos dañados
./gradlew :app:connectedDebugAndroidTest         # rangos, guardado, archivos maliciosos y lo que lee WhatsApp (necesita emulador)
```

Las pruebas de `:app` leen los paquetes como lo haría WhatsApp y aplican las reglas de su validador público. No
sustituyen a una prueba con WhatsApp instalado.

### Pendiente de comprobar en un teléfono real

El desarrollo se ha probado en emuladores con Android 14. Falta confirmar:

- Oír el sonido al tocar el sticker en el teléfono de quien lo recibe. Añadir un paquete a WhatsApp ya está confirmado.
- Cómo responde WhatsApp a **Actualizar en WhatsApp**: se ha probado con una app que lo imita.
- Los colores de los videos: en el emulador algunos tonos varían un poco respecto al original.
- El tiempo y la memoria al quitar el fondo de fotos con el modelo preciso, y el rendimiento con videos largos.

## Estructura

| Módulo | Contenido |
| --- | --- |
| `:core:model` | Proyecto, línea de tiempo, límites de WhatsApp y formatos WebP, GIF y Ogg. Kotlin puro. |
| `:core:media` | Decodificación, composición, recorte de fondos, audio y exportación. |
| `:core:data` | Proyectos, biblioteca, ajustes, galería y conexión con WhatsApp. |
| `:core:designsystem` | Colores, tipografía y componentes. |
| `:app` | Pantallas, navegación y el proveedor que lee WhatsApp. |

## Licencias de terceros

Los textos están en [licenses](licenses) y en Ajustes, dentro de la app: BiRefNet (MIT) y U²-Net (Apache 2.0) para
recortar fondos, ONNX Runtime (MIT), las tipografías Figtree, Anton, Bangers, Bebas Neue, Fredoka y Pacifico (SIL OFL), y AndroidX, Media3,
Kotlin y Coil (Apache 2.0).

BlakeStickerAudio no está afiliada a WhatsApp.
