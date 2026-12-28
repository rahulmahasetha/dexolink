package com.macdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FileNameSafetyTest {

    @Test
    fun keepsNamesInOtherLanguages() {
        assertEquals("नेपाली फोटो.jpg", FileStreamer.sanitizeFilename("नेपाली फोटो.jpg"))
        assertEquals("घर का काम (2).pdf", FileStreamer.sanitizeFilename("घर का काम (2).pdf"))
        assertEquals("report-v3_final.docx", FileStreamer.sanitizeFilename("report-v3_final.docx"))
    }

    @Test
    fun removesPathsAndReservedCharacters() {
        assertEquals("passwd", FileStreamer.sanitizeFilename("../../etc/passwd"))
        assertEquals("a_b_c_.txt", FileStreamer.sanitizeFilename("a:b*c?.txt"))
        assertFalse(FileStreamer.sanitizeFilename("photo\u202Egpj.apk").contains('\u202E'))
        assertTrue(FileStreamer.sanitizeFilename("..").isNotBlank())
    }

    @Test
    fun shortensLongNamesButKeepsTheExtension() {
        val name = FileStreamer.sanitizeFilename("क".repeat(300) + ".jpg")
        assertTrue(name.toByteArray(Charsets.UTF_8).size <= 200)
        assertTrue(name.endsWith(".jpg"))
    }

    @Test
    fun neverLeavesTheDownloadFolder() {
        val dir = Files.createTempDirectory("dexolink").toFile()
        val first = FileStreamer.getSafeDestinationFile(dir, "../../x.txt")
        assertEquals(dir.canonicalPath, first.canonicalFile.parent)
        first.createNewFile()
        assertEquals("x (1).txt", FileStreamer.getSafeDestinationFile(dir, "x.txt").name)
        dir.deleteRecursively()
    }
}
