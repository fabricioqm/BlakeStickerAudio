package dev.blakestickeraudio.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Process
import dev.blakestickeraudio.codec.OggOpus
import dev.blakestickeraudio.codec.Pcm
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import kotlin.concurrent.thread
import kotlin.math.min

/** Decodes the sound of any audio or video file to the editor's format, stored in a cache file. */
object AudioDecoder {
    private const val MAX_US = 15 * 60_000_000L

    fun decode(source: File, target: File, isCancelled: () -> Boolean = { false }, onProgress: (Float) -> Unit = {}) {
        val temporary = File(target.parentFile, target.name + ".tmp")
        target.parentFile?.mkdirs()
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(source.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: throw IOException("El archivo no contiene sonido")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            BufferedOutputStream(FileOutputStream(temporary), 1 shl 17).use { out ->
                val converter = Converter(out)
                run(extractor, codec, format, converter, isCancelled) { us ->
                    if (duration > 0) onProgress((us.toFloat() / duration).coerceIn(0f, 1f))
                }
                if (converter.framesWritten == 0L) throw IOException("El sonido está vacío")
            }
            if (isCancelled()) return
            target.delete()
            if (!temporary.renameTo(target)) throw IOException("No se pudo guardar el sonido")
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
            temporary.delete()
        }
    }

    private fun run(
        extractor: MediaExtractor, codec: MediaCodec, input: MediaFormat, converter: Converter,
        isCancelled: () -> Boolean, onTime: (Long) -> Unit,
    ) {
        converter.setFormat(
            input.getInteger(MediaFormat.KEY_SAMPLE_RATE), input.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var started = false
        var idle = 0
        while (!isCancelled()) {
            if (!inputDone) {
                val index = codec.dequeueInputBuffer(2_000)
                if (index >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                    if (size < 0 || extractor.sampleTime > MAX_US || converter.framesWritten > Pcm.framesFor(MAX_US)) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val index = codec.dequeueOutputBuffer(info, 2_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = codec.outputFormat
                converter.setFormat(
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                    format.intOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT),
                )
            } else if (index >= 0) {
                idle = 0
                if (info.size > 0) {
                    if (!started) {
                        started = true
                        // In many videos the sound starts slightly after the picture: keep them in sync.
                        if (info.presentationTimeUs > 0) converter.silence(info.presentationTimeUs)
                    }
                    val buffer = codec.getOutputBuffer(index)!!
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    converter.write(buffer.order(ByteOrder.nativeOrder()))
                    onTime(info.presentationTimeUs)
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (inputDone && ++idle > 2_000) {
                throw IOException("El decodificador de audio no responde")
            }
        }
    }

    /** Converts any sample rate, channel count and encoding to 48 kHz 16-bit stereo. */
    private class Converter(private val out: BufferedOutputStream) {
        var framesWritten = 0L
            private set
        private var rate = Pcm.SAMPLE_RATE
        private var channels = 2
        private var encoding = AudioFormat.ENCODING_PCM_16BIT

        // Position of the next output frame, in input frames, counted from the previous input frame.
        private var phase = 0.0
        private var lastLeft = 0f
        private var lastRight = 0f
        private var primed = false

        fun setFormat(rate: Int, channels: Int, encoding: Int) {
            // With an absurd rate, each sample of the file would become thousands.
            if (rate !in 4_000..768_000 || channels !in 1..32) throw IOException("Este sonido no se puede abrir en este teléfono")
            this.rate = rate
            this.channels = channels
            this.encoding = encoding
        }

        fun silence(us: Long) = repeat(Pcm.framesFor(min(us, 60_000_000L))) { put(0f, 0f) }

        fun write(buffer: ByteBuffer) {
            val float = encoding == AudioFormat.ENCODING_PCM_FLOAT
            val frames = buffer.remaining() / (channels * if (float) 4 else 2)
            val shorts = if (float) null else buffer.asShortBuffer()
            val floats = if (float) buffer.asFloatBuffer() else null
            val step = rate.toDouble() / Pcm.SAMPLE_RATE
            for (frame in 0 until frames) {
                var left = 0f
                var right = 0f
                for (c in 0 until channels) {
                    val at = frame * channels + c
                    val value = floats?.get(at) ?: (shorts!!.get(at) / 32768f)
                    when {
                        channels == 1 -> { left = value; right = value }
                        c == 0 -> left += value
                        c == 1 -> right += value
                        // Center, surround and low channels go to both sides.
                        else -> { left += value * 0.5f; right += value * 0.5f }
                    }
                }
                if (!primed) {
                    primed = true
                    lastLeft = left
                    lastRight = right
                    phase = 1.0
                }
                while (phase <= 1.0) {
                    val t = phase.toFloat()
                    put(lastLeft + (left - lastLeft) * t, lastRight + (right - lastRight) * t)
                    phase += step
                }
                phase -= 1.0
                lastLeft = left
                lastRight = right
            }
        }

        private fun put(left: Float, right: Float) {
            put((left.coerceIn(-1f, 1f) * 32767).toInt())
            put((right.coerceIn(-1f, 1f) * 32767).toInt())
            framesWritten++
        }

        private fun put(value: Int) {
            out.write(value)
            out.write(value shr 8)
        }
    }

    /** Maps a decoded file, without loading it into memory. */
    fun open(file: File): ShortBuffer? = runCatching {
        RandomAccessFile(file, "r").use { input ->
            input.channel.map(FileChannel.MapMode.READ_ONLY, 0, input.length()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        }
    }.getOrNull()
}

class EncodedAudio(val packets: List<ByteArray>, val timesUs: List<Long>, val format: MediaFormat)

object AudioEncoder {
    /** Encodes 16-bit samples at 48 kHz with one of the phone's encoders. */
    fun encode(samples: ShortArray, channels: Int, mime: String, bitRate: Int): EncodedAudio {
        val format = MediaFormat.createAudioFormat(mime, Pcm.SAMPLE_RATE, channels).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 shl 15)
            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }
        }
        val codec = MediaCodec.createEncoderByType(mime)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val packets = ArrayList<ByteArray>()
            val times = ArrayList<Long>()
            val info = MediaCodec.BufferInfo()
            var outputFormat = format
            var position = 0
            var inputDone = false
            var idle = 0
            while (true) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(2_000)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)!!.order(ByteOrder.nativeOrder())
                        buffer.clear()
                        // Whole frames only, or the channels would be swapped in the next buffer.
                        val count = min(buffer.remaining() / 2 / channels * channels, samples.size - position)
                        buffer.asShortBuffer().put(samples, position, count)
                        val timeUs = Pcm.usFor((position / channels).toLong())
                        position += count
                        inputDone = position >= samples.size
                        val flags = if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                        codec.queueInputBuffer(index, 0, count * 2, timeUs, flags)
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 2_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    outputFormat = codec.outputFormat
                } else if (index >= 0) {
                    idle = 0
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val data = ByteArray(info.size)
                        codec.getOutputBuffer(index)!!.apply { position(info.offset) }.get(data)
                        packets += data
                        times += info.presentationTimeUs
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (inputDone && ++idle > 2_000) {
                    throw IOException("El codificador de audio no responde")
                }
            }
            if (packets.isEmpty()) throw IOException("No se pudo codificar el sonido")
            return EncodedAudio(packets, times, outputFormat)
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    /** Creates a sound for a WhatsApp sticker: Opus in an Ogg file, mono, as WhatsApp recommends. */
    fun stickerSound(mono: ShortArray, bitRate: Int = 48_000): ByteArray {
        // Extra silence at the end, so the encoder's own delay never cuts the real sound. It is trimmed when writing.
        val padded = mono.copyOf(mono.size + Pcm.SAMPLE_RATE / 10)
        val encoded = encode(padded, 1, MediaFormat.MIMETYPE_AUDIO_OPUS, bitRate)
        val header = encoded.format.getByteBuffer("csd-0")?.let { buffer -> ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) } }
        return OggOpus.write(encoded.packets, 1, OggOpus.preSkipFrom(header), mono.size.toLong())
    }
}

/** Plays the project's mixed sound and acts as the preview's clock, so picture and sound cannot drift apart. */
class PcmPlayer {
    @Volatile private var active: Session? = null

    val isPlaying: Boolean get() = active != null

    /** Position of the sound being heard, or null if nothing is playing. */
    val positionUs: Long? get() = active?.positionUs()

    fun play(samples: ShortArray, fromUs: Long, onEnd: () -> Unit) {
        stop()
        active = Session(samples, fromUs, onEnd).also { it.start() }
    }

    fun stop() {
        active?.cancel()
        active = null
    }

    private inner class Session(private val samples: ShortArray, private val fromUs: Long, private val onEnd: () -> Unit) {
        @Volatile private var cancelled = false
        private val firstFrame = Pcm.framesFor(fromUs)
        private val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(Pcm.SAMPLE_RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build(),
            )
            .setBufferSizeInBytes(
                AudioTrack.getMinBufferSize(
                    Pcm.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT,
                ) * 2,
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        fun positionUs(): Long = fromUs + Pcm.usFor(runCatching { track.playbackHeadPosition }.getOrDefault(0).toLong() and 0xFFFFFFFFL)

        fun start() {
            thread(name = "preview-audio") {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                try {
                    track.play()
                    var position = firstFrame * Pcm.CHANNELS
                    while (!cancelled && position < samples.size) {
                        val written = track.write(samples, position, min(4096, samples.size - position))
                        if (written <= 0) break
                        position += written
                    }
                    // Silence pushes the last samples out. Calling stop() instead would reset the clock to zero.
                    val frames = samples.size / Pcm.CHANNELS - firstFrame
                    if (!cancelled) track.write(ShortArray(track.bufferSizeInFrames * Pcm.CHANNELS), 0, track.bufferSizeInFrames * Pcm.CHANNELS)
                    var waited = 0
                    while (!cancelled && track.playbackHeadPosition < frames && waited++ < 60) Thread.sleep(15)
                } finally {
                    runCatching { track.release() }
                    if (!cancelled) {
                        if (active === this) active = null
                        onEnd()
                    }
                }
            }
        }

        fun cancel() {
            cancelled = true
            runCatching {
                track.pause()
                track.flush()
            }
        }
    }
}
