package com.btremote.app

import com.btremote.app.bluetooth.HidDescriptors
import com.btremote.app.bluetooth.HidKeyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HidDescriptorTests {

    @Test
    fun descriptorIsNonEmpty() {
        assertTrue(HidDescriptors.COMBINED_DESCRIPTOR.isNotEmpty())
    }

    @Test
    fun reportIdsAreUnique() {
        val mouse = HidDescriptors.REPORT_ID_MOUSE.toInt()
        val keyboard = HidDescriptors.REPORT_ID_KEYBOARD.toInt()
        val consumer = HidDescriptors.REPORT_ID_CONSUMER.toInt()
        assertTrue(setOf(mouse, keyboard, consumer).size == 3)
    }

    @Test
    fun fromCharResolvesLowercaseLetters() {
        val (key, modifier) = HidKeyCode.fromChar('a')!!
        assertEquals(HidKeyCode.A, key)
        assertEquals(0, modifier)
    }

    @Test
    fun fromCharResolvesUppercaseLetters() {
        val (key, modifier) = HidKeyCode.fromChar('A')!!
        assertEquals(HidKeyCode.A, key)
        assertNotNull(modifier)
        assertTrue(modifier != 0)
    }

    @Test
    fun descriptorAdvertisesHiResScrollResolutionMultiplierWithBalancedCollections() {
        val desc = HidDescriptors.COMBINED_DESCRIPTOR
        // Verify 0x09, 0x48 (Usage: Resolution Multiplier) is present
        var foundResMult = false
        for (i in 0 until desc.size - 1) {
            if (desc[i] == 0x09.toByte() && desc[i + 1] == 0x48.toByte()) {
                foundResMult = true
                break
            }
        }
        assertTrue("Expected Resolution Multiplier (0x09, 0x48) in HID descriptor", foundResMult)

        // Walk short HID items to verify Collection (0xA1) / End Collection (0xC0) balance
        var depth = 0
        var idx = 0
        while (idx < desc.size) {
            val prefix = desc[idx].toInt() and 0xFF
            val sizeCode = prefix and 0x03
            val dataLen = if (sizeCode == 3) 4 else sizeCode
            val tagAndType = prefix and 0xFC
            if (tagAndType == 0xA0) depth++       // Collection
            else if (tagAndType == 0xC0) depth--  // End Collection
            assertTrue("Collection depth went negative at byte $idx", depth >= 0)
            idx += 1 + dataLen
        }
        assertEquals("HID Collections must be balanced", 0, depth)
        assertEquals("Descriptor parser must end exactly at byte array end", desc.size, idx)
    }
}
