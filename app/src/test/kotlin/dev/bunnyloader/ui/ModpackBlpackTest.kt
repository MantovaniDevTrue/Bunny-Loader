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

}
