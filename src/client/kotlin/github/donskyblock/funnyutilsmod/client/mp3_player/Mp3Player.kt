package github.donskyblock.funnyutilsmod.client.mp3_player

import javazoom.jl.decoder.Bitstream
import javazoom.jl.decoder.Decoder
import javazoom.jl.decoder.SampleBuffer
import net.fabricmc.loader.api.FabricLoader
import org.lwjgl.BufferUtils
import org.lwjgl.openal.AL10
import org.lwjgl.openal.AL11 // ✅ add this
import java.io.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.max

/**
 * Full-file MP3 player with DISK PCM cache.
 */
object Mp3Player {

    // ---------------- OpenAL ----------------

    private var sourceId = -1
    private var bufferId = -1

    enum class State { STOPPED, PLAYING, PAUSED }
    @Volatile private var state = State.STOPPED

    private var volume = 1.0f

    // Used for duration math / fallback
    @Volatile private var bytesPerSecond = 1
    @Volatile private var totalPcmBytes: Long = 0L

    // ---------------- Disk cache ----------------

    private val configDir: File =
        FabricLoader.getInstance().configDir.toFile().resolve("funnyutilsmod")

    private val pcmCacheDir: File = configDir.resolve("pcm_cache")

    private data class CacheMeta(
        val format: Int,
        val sampleRate: Int,
        val bytesPerSecond: Int,
        val totalPcmBytes: Long,
        val pcmFile: File
    )

    private val metaCache = HashMap<String, CacheMeta>() // key -> meta

    // ---------------- Background worker ----------------

    private val queue = LinkedBlockingQueue<File>()
    private val queued = HashSet<String>()
    private val workerStarted = AtomicBoolean(false)

    private const val DECODE_COOLDOWN_MS = 1500L

    private fun ensureWorker() {
        if (workerStarted.compareAndSet(false, true)) {
            pcmCacheDir.mkdirs()

            thread(name = "Mp3Player-DiskCacheWorker", isDaemon = true) {
                while (true) {
                    try {
                        val file = queue.poll(1, TimeUnit.SECONDS) ?: continue
                        val key = cacheKey(file)

                        synchronized(queued) { queued.remove(key) }

                        if (isCachedOnDisk(file)) continue
                        decodeToDisk(file)
                        Thread.sleep(DECODE_COOLDOWN_MS)
                    } catch (_: Throwable) {
                        // keep worker alive
                    }
                }
            }
        }
    }

    // ---------------- Public API ----------------

    fun play(file: File, onFinished: (() -> Unit)? = null) {
        if (!file.exists()) return
        stop()

        configDir.mkdirs()
        pcmCacheDir.mkdirs()

        val meta = getOrCreateCache(file)

        val pcmBytes = meta.pcmFile.readBytes()
        if (pcmBytes.isEmpty()) return

        if (sourceId == -1) sourceId = AL10.alGenSources()
        if (bufferId == -1) bufferId = AL10.alGenBuffers()

        val bb: ByteBuffer = BufferUtils.createByteBuffer(pcmBytes.size)
        bb.put(pcmBytes)
        bb.flip()

        AL10.alBufferData(bufferId, meta.format, bb, meta.sampleRate)
        AL10.alSourcei(sourceId, AL10.AL_BUFFER, bufferId)
        AL10.alSourcef(sourceId, AL10.AL_GAIN, volume)

        // Track info for HUD
        bytesPerSecond = meta.bytesPerSecond
        totalPcmBytes = meta.totalPcmBytes

        // ✅ Reset playback offset explicitly (AL_SEC_OFFSET is AL11)
        runCatching { AL10.alSourcef(sourceId, AL11.AL_SEC_OFFSET, 0f) }

        state = State.PLAYING
        AL10.alSourcePlay(sourceId)

        thread(name = "Mp3Player-FinishPoll", isDaemon = true) {
            try {
                while (state == State.PLAYING) {
                    val s = AL10.alGetSourcei(sourceId, AL10.AL_SOURCE_STATE)
                    if (s == AL10.AL_STOPPED) {
                        state = State.STOPPED
                        onFinished?.invoke()
                        return@thread
                    }
                    Thread.sleep(40)
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun preload(file: File) {
        if (!file.exists()) return
        ensureWorker()

        val key = cacheKey(file)
        if (isCachedOnDisk(file)) return

        synchronized(queued) {
            if (!queued.add(key)) return
        }
        queue.offer(file)
    }

    fun preloadAll(files: List<File>) {
        if (files.isEmpty()) return
        for (f in files) preload(f)
    }

    fun pause() {
        if (state == State.PLAYING) {
            state = State.PAUSED
            if (sourceId != -1) AL10.alSourcePause(sourceId)
        }
    }

    fun resume() {
        if (state == State.PAUSED) {
            state = State.PLAYING
            if (sourceId != -1) AL10.alSourcePlay(sourceId)
        }
    }

    fun stop() {
        state = State.STOPPED
        if (sourceId != -1) {
            runCatching { AL10.alSourceStop(sourceId) }
            runCatching { AL10.alSourcei(sourceId, AL10.AL_BUFFER, 0) }
        }
    }

    fun isPlaying() = state == State.PLAYING
    fun isPaused() = state == State.PAUSED

    fun setVolume(v: Float) {
        volume = v.coerceIn(0f, 1f)
        if (sourceId != -1) runCatching { AL10.alSourcef(sourceId, AL10.AL_GAIN, volume) }
    }

    fun getVolume() = volume

    /**
     * Accurate playback cursor (seconds) from OpenAL
     */
    fun getPositionSeconds(): Double {
        if (sourceId == -1) return 0.0
        if (state == State.STOPPED) return 0.0

        val sec = runCatching {
            AL10.alGetSourcef(sourceId, AL11.AL_SEC_OFFSET).toDouble() // ✅ AL11 here too
        }.getOrDefault(0.0)

        return sec.coerceAtLeast(0.0)
    }

    /**
     * Accurate duration from cached PCM size
     */
    fun getDurationSeconds(): Double {
        val bps = max(1, bytesPerSecond)
        val total = max(0L, totalPcmBytes)
        if (total <= 0L) return 0.0
        return total.toDouble() / bps.toDouble()
    }

    // ---------------- Cache internals ----------------

    private fun getOrCreateCache(file: File): CacheMeta {
        val key = cacheKey(file)

        synchronized(metaCache) {
            metaCache[key]?.let { meta ->
                if (meta.pcmFile.exists()) return meta
            }
        }

        val metaFile = metaPath(file)
        val pcmFile = pcmPath(file)
        if (metaFile.exists() && pcmFile.exists()) {
            val meta = readMeta(metaFile, pcmFile)
            synchronized(metaCache) { metaCache[key] = meta }
            return meta
        }

        val meta = decodeToDisk(file)
        synchronized(metaCache) { metaCache[key] = meta }
        return meta
    }

    private fun isCachedOnDisk(file: File): Boolean =
        metaPath(file).exists() && pcmPath(file).exists()

    private fun decodeToDisk(file: File): CacheMeta {
        pcmCacheDir.mkdirs()

        val decoded = decodeMp3(file)

        val pcmFile = pcmPath(file)
        val metaFile = metaPath(file)

        FileOutputStream(pcmFile).use { it.write(decoded.pcmBytes) }

        val metaText = buildString {
            append("format=").append(decoded.format).append("\n")
            append("sampleRate=").append(decoded.sampleRate).append("\n")
            append("bytesPerSecond=").append(decoded.bytesPerSecond).append("\n")
            append("totalPcmBytes=").append(decoded.pcmBytes.size.toLong()).append("\n")
        }
        metaFile.writeText(metaText, Charsets.UTF_8)

        return CacheMeta(
            decoded.format,
            decoded.sampleRate,
            decoded.bytesPerSecond,
            decoded.pcmBytes.size.toLong(),
            pcmFile
        )
    }

    private fun readMeta(metaFile: File, pcmFile: File): CacheMeta {
        var format = AL10.AL_FORMAT_STEREO16
        var sampleRate = 44100
        var bytesPerSecond = 44100 * 2 * 2
        var totalPcmBytes = pcmFile.length()

        metaFile.readLines().forEach { line ->
            val (k, v) = line.split("=", limit = 2).let {
                it[0].trim() to it.getOrElse(1) { "" }.trim()
            }
            when (k) {
                "format" -> format = v.toIntOrNull() ?: format
                "sampleRate" -> sampleRate = v.toIntOrNull() ?: sampleRate
                "bytesPerSecond" -> bytesPerSecond = v.toIntOrNull() ?: bytesPerSecond
                "totalPcmBytes" -> totalPcmBytes = v.toLongOrNull() ?: totalPcmBytes
            }
        }

        if (totalPcmBytes <= 0L) totalPcmBytes = pcmFile.length()

        return CacheMeta(format, sampleRate, bytesPerSecond, totalPcmBytes, pcmFile)
    }

    private fun cacheKey(file: File): String {
        val s = file.absolutePath + "|" + file.length() + "|" + file.lastModified()
        return sha1(s)
    }

    private fun pcmPath(file: File): File = pcmCacheDir.resolve(cacheKey(file) + ".pcm")
    private fun metaPath(file: File): File = pcmCacheDir.resolve(cacheKey(file) + ".meta")

    private fun sha1(s: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        val b = md.digest(s.toByteArray(Charsets.UTF_8))
        return b.joinToString("") { "%02x".format(it) }
    }

    // ---------------- Decoding ----------------

    private data class Decoded(
        val pcmBytes: ByteArray,
        val format: Int,
        val sampleRate: Int,
        val bytesPerSecond: Int
    )

    private fun decodeMp3(file: File): Decoded {
        BufferedInputStream(FileInputStream(file)).use { input ->
            val bitstream = Bitstream(input)
            val decoder = Decoder()

            var channels = 0
            var sampleRate = 0

            val out = ByteArrayOutputStream(1024 * 1024)

            while (true) {
                val header = bitstream.readFrame() ?: break
                val decoded = decoder.decodeFrame(header, bitstream) as SampleBuffer
                bitstream.closeFrame()

                if (channels == 0) {
                    channels = decoded.channelCount
                    sampleRate = header.frequency()
                }

                val pcm = decoded.buffer
                val n = decoded.bufferLength
                for (i in 0 until n) {
                    val s = pcm[i].toInt()
                    out.write(s and 0xFF)
                    out.write((s shr 8) and 0xFF)
                }
            }

            runCatching { bitstream.close() }

            val format =
                if (channels == 1) AL10.AL_FORMAT_MONO16 else AL10.AL_FORMAT_STEREO16

            val bytes = out.toByteArray()
            val bps = max(1, sampleRate * channels * 2)

            return Decoded(bytes, format, sampleRate, bps)
        }
    }
}
