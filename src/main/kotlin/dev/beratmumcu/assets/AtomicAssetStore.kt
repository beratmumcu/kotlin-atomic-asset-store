package dev.beratmumcu.assets

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.HexFormat

/** One store per pack. Use a dedicated, private directory shared only with cooperating callers. */
class AtomicAssetStore internal constructor(private val root: Path, private val publish: (Path, Path) -> Unit) {
    constructor(root: Path) : this(root, { source, target -> Files.move(source, target, ATOMIC_MOVE) })
    companion object {
        private val monitor = Any()
        private val assetName = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,79}")
        private val directoryName = Regex("generation-([0-9]{19})")
        private const val MANIFEST = "_manifest"
        private const val MAX_FILES = 128
        private const val MAX_BYTES = 16L * 1024 * 1024
        private const val MAX_MANIFEST = 24_000
    }

    data class Snapshot(val generation: Long, val assets: Map<String, ByteArray>)

    /** Reads independent copies of the newest intact committed generation. */
    fun read(): Snapshot? = locked { generations().firstNotNullOfOrNull(::readGeneration) }

    /** Publishes all assets together. Failure before the move leaves the current generation readable. */
    fun install(assets: Map<String, ByteArray>, validate: (String, ByteArray) -> Unit = { _, _ -> }): Long {
        require(assets.size in 1..MAX_FILES && assets.keys.all(assetName::matches))
        require(assets.values.sumOf { it.size.toLong() } <= MAX_BYTES)
        require(assets.keys.map { it.lowercase() }.distinct().size == assets.size)
        val copy = assets.toSortedMap().mapValues { it.value.copyOf() }
        copy.forEach { (name, bytes) -> validate(name, bytes.copyOf()) }
        return locked {
            val old = generations()
            val previous = old.firstNotNullOfOrNull(::readGeneration)?.generation
            val next = Math.addExact(old.firstOrNull()?.let(::number) ?: 0L, 1L)
            val stage = Files.createTempDirectory(root, ".asset-stage-")
            try {
                for ((name, bytes) in copy) write(stage.resolve(name), bytes)
                val record = copy.entries.joinToString("\n", postfix = "\n") { (name, bytes) ->
                    "$name ${bytes.size} ${digest(bytes)}"
                }
                write(stage.resolve(MANIFEST), record.toByteArray(Charsets.US_ASCII))
                // Same-parent rename publishes the complete directory, including its integrity record.
                publish(stage, root.resolve("generation-${next.toString().padStart(19, '0')}"))
            } finally {
                clean(stage)
            }
            // Keep the previous *valid* generation, even if a newer damaged one existed.
            old.filter { number(it) != previous }.forEach(::clean)
            next
        }
    }

    private fun generations(): List<Path> = Files.list(root).use { items ->
        items.filter { directoryName.matches(it.fileName.toString()) && Files.isDirectory(it, NOFOLLOW_LINKS) }
            .sorted(Comparator.comparingLong<Path>(::number).reversed()).toList()
    }

    private fun number(dir: Path) = dir.fileName.toString().substringAfter('-').toLong()

    private fun readGeneration(dir: Path): Snapshot? {
        try {
            val manifest = dir.resolve(MANIFEST)
            if (!Files.isRegularFile(manifest, NOFOLLOW_LINKS) || Files.size(manifest) > MAX_MANIFEST) return null
            val lines = Files.readAllLines(manifest, Charsets.US_ASCII)
            if (lines.size !in 1..MAX_FILES) return null
            val assets = linkedMapOf<String, ByteArray>()
            var total = 0L
            for (line in lines) {
                val parts = line.split(' ')
                if (parts.size != 3) return null
                val (name, size, hash) = parts
                val expected = size.toLongOrNull() ?: return null
                if (!assetName.matches(name) || expected < 0 || expected > MAX_BYTES - total ||
                    assets.keys.any { it.equals(name, ignoreCase = true) }) return null
                val file = dir.resolve(name)
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) != expected) return null
                val bytes = Files.readAllBytes(file)
                if (bytes.size.toLong() != expected || digest(bytes) != hash) return null
                assets[name] = bytes
                total += expected
            }
            return Snapshot(number(dir), assets)
        } catch (error: java.nio.file.NoSuchFileException) {
            return null
        } catch (error: java.nio.charset.CharacterCodingException) {
            return null
        }
    }

    private fun <T> locked(action: () -> T): T = synchronized(monitor) {
        Files.createDirectories(root)
        FileChannel.open(root.resolve(".lock"), CREATE, WRITE).use { channel ->
            channel.lock().use {
                // A killed process may leave a staging directory. Readers never select it.
                Files.newDirectoryStream(root, ".asset-stage-*").use { it.forEach(::clean) }
                action()
            }
        }
    }

    private fun write(file: Path, data: ByteArray) {
        FileChannel.open(file, CREATE_NEW, WRITE).use { channel ->
            val bytes = ByteBuffer.wrap(data)
            while (bytes.hasRemaining()) channel.write(bytes)
            channel.force(true)
        }
    }

    private fun digest(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun clean(dir: Path) {
        try {
            if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) return
            Files.newDirectoryStream(dir).use { entries -> entries.forEach { Files.deleteIfExists(it) } }
            Files.deleteIfExists(dir)
        } catch (_: IOException) {
            // Cleanup can be retried. It never changes which committed directory is selected.
        }
    }
}
