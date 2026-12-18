package com.appsample.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LuxinModuleContractTest {

    @Test
    fun `recognizes Luxin module and legacy export actions`() {
        assertTrue(LuxinModuleContract.isLuxinAction(LuxinModuleContract.ACTION_IMPORT_APPSAMPLE))
        assertTrue(LuxinModuleContract.isLuxinAction(LuxinModuleContract.LEGACY_ACTION_EXPORT))
        assertFalse(LuxinModuleContract.isLuxinAction("android.intent.action.MAIN"))
        assertFalse(LuxinModuleContract.isLuxinAction(null))
    }

    @Test
    fun `formats import mode subtitle`() {
        assertEquals("Режим: слияние", LuxinModuleContract.formatImportModeLabel("MERGE"))
        assertEquals("Режим: слияние", LuxinModuleContract.formatImportModeLabel("merge"))
        assertEquals("Режим: замена", LuxinModuleContract.formatImportModeLabel("REPLACE"))
        assertNull(LuxinModuleContract.formatImportModeLabel(null))
        assertNull(LuxinModuleContract.formatImportModeLabel("unknown"))
    }
}
