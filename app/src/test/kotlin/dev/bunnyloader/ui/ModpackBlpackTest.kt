package dev.bunnyloader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ModpackBlpackTest {
    private val pack = Modpack("Meu Pack", listOf(
        ModpackItem("uid-1", "Split", "1.3.6", "mod"),
        ModpackItem("uid-2", "Textura", "2.0", "textures"),
    ))

    @Test fun roundTrip() {
        assertEquals(pack, parseBlpack(blpackText(pack)))
    }

    @Test fun exportedTextIsPrettyAndOrdered() {
        val text = blpackText(pack)
        assertTrue(text.startsWith("{\n  \"format\": \"blpack\","))
        assertTrue(text.contains("\n    {\n      \"uid\": \"uid-1\","))
        assertTrue(text.indexOf("\"format\"") < text.indexOf("\"name\""))
        assertTrue(text.indexOf("\"uid\"") < text.indexOf("\"version\""))
    }

    @Test fun legacyOneLineStillImports() {
        val legacy = "{\"format\":\"blpack\",\"formatVersion\":1,\"name\":\"Meu Pack\"," +
            "\"items\":[{\"uid\":\"uid-1\",\"name\":\"Split\",\"version\":\"1.3.6\",\"kind\":\"mod\"}]}"
        assertEquals(Modpack("Meu Pack", listOf(pack.items[0])), parseBlpack(legacy))
    }



    @Test fun invalidJsonIsNamed() {
        val e = assertThrows(BlpackException::class.java) { parseBlpack("not json") }
        assertEquals("ModpackInvalid", e.key)
    }

    @Test fun unknownFormatVersionIsNamed() {
        val text = blpackText(pack).replace("\"formatVersion\": 2", "\"formatVersion\": 99")
        val e = assertThrows(BlpackException::class.java) { parseBlpack(text) }
        assertEquals("ModpackUnknownFormat", e.key)
    }

    @Test fun duplicateUidIsBadItem() {
        val dup = Modpack("X", listOf(pack.items[0], pack.items[0]))
        val e = assertThrows(BlpackException::class.java) { parseBlpack(blpackText(dup)) }
        assertEquals("ModpackBadItem", e.key)
    }

    @Test fun blankUidIsBadItem() {
        val bad = Modpack("X", listOf(ModpackItem("", "Sem uid", "1", "mod")))
        val e = assertThrows(BlpackException::class.java) { parseBlpack(blpackText(bad)) }
        assertEquals("ModpackBadItem", e.key)
    }

    @Test fun tooManyItemsIsInvalid() {
        val many = Modpack("X", (1..501).map { ModpackItem("uid-$it", "M$it", "1", "mod") })
        val e = assertThrows(BlpackException::class.java) { parseBlpack(blpackText(many)) }
        assertEquals("ModpackInvalid", e.key)
    }


    private fun packageBytes(uid: String, version: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write("{\"uid\":\"$uid\",\"id\":\"x\",\"name\":\"X\",\"version\":\"$version\"}".toByteArray())
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private fun packageBytes(uid: String, version: String, vararg entries: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write("{\"uid\":\"$uid\",\"id\":\"x\",\"name\":\"X\",\"version\":\"$version\"}".toByteArray())
            zip.closeEntry()
            for (e in entries) { zip.putNextEntry(ZipEntry(e)); zip.write(byteArrayOf(1)); zip.closeEntry() }
        }
        return out.toByteArray()
    }

    private fun containerFile(embedded: Map<String, ByteArray>): File {
        val file = Files.createTempFile("pack", ".blpack").toFile()
        file.outputStream().use { out ->
            writeBlpack(pack, embedded.mapValues { (_, b) -> { o: java.io.OutputStream -> o.write(b) } }, out)
        }
        return file
    }

    @Test fun containerRoundTripWithEmbedded() {
        val parsed = parseBlpackContainer(
            containerFile(mapOf("uid-1" to packageBytes("uid-1", "1.3.6"))),
            Files.createTempDirectory("embedded").toFile())
        assertEquals(pack.items, parsed.items)
        assertEquals("1.3.6", parsed.embeddedVersions["uid-1"])
        assertTrue(File(parsed.embeddedFiles.getValue("uid-1")).isFile)
        assertEquals(emptyList<String>(), parsed.badEmbedded)
    }

    @Test fun legacyZipNamedContainerStillImports() {
        // Export da v42 saía ".blpack.zip"; o import valida pelo conteúdo.
        val zipNamed = File(containerFile(mapOf("uid-1" to packageBytes("uid-1", "1.3.6"))).path + ".zip")
        containerFile(mapOf("uid-1" to packageBytes("uid-1", "1.3.6"))).copyTo(zipNamed, overwrite = true)
        val parsed = parseBlpackContainer(zipNamed, Files.createTempDirectory("e").toFile())
        assertEquals(pack.items, parsed.items)
        assertEquals("1.3.6", parsed.embeddedVersions["uid-1"])
    }

    @Test fun embeddedDllStrippedWhenSourcePresent() {
        val parsed = parseBlpackContainer(
            containerFile(mapOf("uid-1" to packageBytes("uid-1", "1.3.6", "x.cs", "x.dll", "bin/x.dll"))),
            Files.createTempDirectory("e").toFile())
        val names = java.util.zip.ZipFile(File(parsed.embeddedFiles.getValue("uid-1")))
            .use { it.entries().toList().map { e -> e.name } }
        assertTrue("x.cs" in names); assertTrue("x.dll" !in names)
        assertEquals(emptyList<String>(), parsed.dllOnlyEmbedded)
    }

    @Test fun embeddedDllOnlyIsFlagged() {
        val parsed = parseBlpackContainer(
            containerFile(mapOf("uid-1" to packageBytes("uid-1", "1.3.6", "x.dll"))),
            Files.createTempDirectory("e").toFile())
        assertEquals(listOf("Split"), parsed.dllOnlyEmbedded)
    }

    @Test fun containerRejectsCorruptAndDivergentEmbedded() {
        val parsed = parseBlpackContainer(containerFile(mapOf(
            "uid-1" to "not a zip".toByteArray(),
            "uid-2" to packageBytes("other-uid", "2.0"))),
            Files.createTempDirectory("e").toFile())
        assertEquals(emptyMap<String, String>(), parsed.embeddedFiles)
        assertEquals(listOf("Split", "Textura"), parsed.badEmbedded)
    }

    @Test fun corruptContainerIsNamed() {
        val file = Files.createTempFile("bad", ".blpack").toFile()
        file.writeText("PK not really a zip")
        val e = assertThrows(BlpackException::class.java) {
            parseBlpackContainer(file, Files.createTempDirectory("e").toFile())
        }
        assertEquals("ModpackInvalid", e.key)
    }

    private fun storeWith(vararg names: String): Pair<ModpackStore, File> {
        val file = Files.createTempFile("modpacks", ".json").toFile()
        val store = ModpackStore(file)
        for (name in names) store.save(Modpack(name, pack.items))
        return store to file
    }

    @Test fun deleteOneAndSeveral() {
        val (store, _) = storeWith("a", "b", "c")
        assertEquals(1, store.delete(setOf("b")))
        assertEquals(listOf("a", "c"), store.list().map { it.name })
        assertEquals(2, store.delete(setOf("a", "c", "missing")))
        assertEquals(emptyList<Modpack>(), store.list())
        assertEquals(0, store.delete(setOf("a")))
    }

    @Test fun deleteKeepsPreviousUnlessItWasDeleted() {
        val (store, _) = storeWith("a", "b")
        store.savePrevious(Modpack("a", pack.items))
        store.delete(setOf("b")); assertEquals("a", store.previous()?.name)
        store.delete(setOf("a")); assertEquals(null, store.previous())
    }

    @Test fun storeIsPrettyAndReadsLegacy() {
        val (store, file) = storeWith("a")
        assertTrue(file.readText().startsWith("{\n  \"packs\": ["))
        file.writeText("{\"packs\":[{\"name\":\"old\",\"items\":[]}]}")
        assertEquals(listOf("old"), store.list().map { it.name })
    }

    @Test fun corruptStoreIsSafe() {
        val file = Files.createTempFile("modpacks", ".json").toFile()
        file.writeText("{not json")
        val store = ModpackStore(file)
        assertEquals(emptyList<Modpack>(), store.list())
        assertEquals(0, store.delete(setOf("a"))); store.save(pack)
        assertEquals(listOf(pack.name), store.list().map { it.name })
    }


    @Test fun exportMimeKeepsBlpackExtension() {
        // "application/zip" fazia o Android acrescentar ".zip" ao nome.
        assertEquals("application/octet-stream", BLPACK_MIME)
        assertTrue(blpackFileName("Meu Pack").endsWith(".blpack"))
    }


    @Test fun fileNameIsAsciiSafe() {
        assertEquals("Meu-Pack.blpack", blpackFileName("Meu Pack!"))
        assertEquals("Acao.blpack", blpackFileName("Ação"))
        assertEquals("modpack.blpack", blpackFileName("!!!"))
    }


    @Test fun embeddedSurvivesStoreRoundTrip() {
        val file = Files.createTempFile("store", ".json").toFile()
        val store = ModpackStore(file)
        val withEmbedded = pack.copy(
            embeddedFiles = mapOf("uid-1" to "/data/uid-1.bl"),
            embeddedVersions = mapOf("uid-1" to "1.3.6"),
            badEmbedded = listOf("Quebrado"), dllOnlyEmbedded = listOf("SoDll"))
        store.save(withEmbedded)
        assertEquals(withEmbedded, store.list().single())
    }

    @Test fun uidTraversalIsBadItem() {
        val bad = Modpack("X", listOf(ModpackItem("../evil", "E", "1", "mod")))
        val e = assertThrows(BlpackException::class.java) { parseBlpack(blpackText(bad)) }
        assertEquals("ModpackBadItem", e.key)
    }

    @Test fun containerWithTwoEmbeddedKeepsBoth() {
        val parsed = parseBlpackContainer(containerFile(mapOf(
            "uid-1" to packageBytes("uid-1", "1.3.6"),
            "uid-2" to packageBytes("uid-2", "2.0"))),
            Files.createTempDirectory("e").toFile())
        assertEquals(setOf("uid-1", "uid-2"), parsed.embeddedFiles.keys)
        assertEquals(emptyList<String>(), parsed.badEmbedded)
    }
}
