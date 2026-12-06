package com.junkfood.seal

import com.junkfood.seal.util.ImageCommandPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageCommandPresetTest {
    @Test fun sameCommandIsRecognized() {
        assertTrue(ImageCommandPreset.matches(ImageCommandPreset.COMMAND))
        assertTrue(ImageCommandPreset.matches("  " + ImageCommandPreset.COMMAND.replace(" ", "\n  ")))
        assertFalse(ImageCommandPreset.matches("--write-thumbnail"))
    }

    @Test fun existingNamesArePreserved() {
        assertEquals("Images Downloader", ImageCommandPreset.availableName(emptyList()))
        assertEquals("Images Downloader (built-in)", ImageCommandPreset.availableName(listOf("images downloader")))
        assertEquals("Images Downloader (built-in) 2", ImageCommandPreset.availableName(listOf("Images Downloader", "Images Downloader (built-in)")))
    }
}
