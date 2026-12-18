package dev.beratmumcu.assets

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AtomicAssetStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val root get() = folder.root.toPath()
    private fun pack(value: Int) = mapOf("asset.bin" to byteArrayOf(value.toByte()), "readme.txt" to byteArrayOf(5))
    private fun verify(value: Int) {
        val current = checkNotNull(AtomicAssetStore(root).read())
        assertArrayEquals(pack(value).getValue("asset.bin"), current.assets["asset.bin"])
        assertArrayEquals(byteArrayOf(5), current.assets["readme.txt"])
    }

    @Test fun firstInstallAndReadCopies() {
        val store = AtomicAssetStore(root)
        assertNull(store.read())
        val supplied = pack(1)
        assertEquals(1L, store.install(supplied))
        supplied.getValue("asset.bin")[0] = 0
        store.read()!!.assets.getValue("asset.bin")[0] = 0
        verify(1)
    }

    @Test fun corruptLatestFallsBackAndCanBeReplaced() {
        val store = AtomicAssetStore(root)
        store.install(pack(1))
        store.install(pack(2))
        Files.write(root.resolve("generation-0000000000000000002/asset.bin"), byteArrayOf(3))
        verify(1)
        assertEquals(3L, store.install(pack(4)))
        Files.delete(root.resolve("generation-0000000000000000003/readme.txt"))
        verify(1)
    }

    @Test fun failedPublishAndValidationKeepOldData() {
        AtomicAssetStore(root).install(pack(1))
        assertThrows(IOException::class.java) {
            AtomicAssetStore(root) { _, _ -> throw IOException("rename failed") }.install(pack(2))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AtomicAssetStore(root).install(pack(3)) { _, _ -> throw IllegalArgumentException("invalid asset") }
        }
        verify(1)
    }

    @Test fun rejectsUnsafeNamesAndBounds() {
        val store = AtomicAssetStore(root)
        for (invalid in listOf(mapOf("../secret" to byteArrayOf()), mapOf("_manifest" to byteArrayOf()),
            mapOf("frame" to byteArrayOf(), "FRAME" to byteArrayOf()), emptyMap(),
            (1..129).associate { "asset$it" to byteArrayOf() })) {
            assertThrows(IllegalArgumentException::class.java) { store.install(invalid) }
        }
    }

    @Test fun parallelInstancesGetDistinctGenerations() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val writes = (1..8).map { value -> pool.submit<Long> { AtomicAssetStore(root).install(pack(value)) } }
            assertEquals((1L..8L).toSet(), writes.map { it.get(10, TimeUnit.SECONDS) }.toSet())
            assertEquals(8L, AtomicAssetStore(root).read()!!.generation)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun forcedProcessExitBeforeAndAfterAtomicPublish() {
        AtomicAssetStore(root).install(pack(1))
        val classpath = listOf(CrashInstaller::class.java, AtomicAssetStore::class.java, Unit::class.java)
            .joinToString(File.pathSeparator) { File(it.protectionDomain.codeSource.location.toURI()).path }
        for (phase in listOf("before", "after")) {
            val child = ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classpath, CrashInstaller::class.java.name, root.toString(), phase)
                .redirectErrorStream(true).start()
            try {
                assertTrue("Timed out at $phase", child.waitFor(15, TimeUnit.SECONDS))
                assertEquals(child.inputStream.bufferedReader().readText(), 37, child.exitValue())
                verify(if (phase == "before") 1 else 2)
            } finally {
                if (child.isAlive) child.destroyForcibly()
            }
        }
    }

    object CrashInstaller {
        @JvmStatic fun main(args: Array<String>) {
            AtomicAssetStore(Path.of(args[0])) { from, to ->
                if (args[1] == "before") Runtime.getRuntime().halt(37)
                Files.move(from, to, ATOMIC_MOVE)
                Runtime.getRuntime().halt(37)
            }.install(mapOf("asset.bin" to byteArrayOf(2), "readme.txt" to byteArrayOf(5)))
        }
    }
}
