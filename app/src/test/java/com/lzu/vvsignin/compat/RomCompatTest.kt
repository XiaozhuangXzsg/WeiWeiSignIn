package com.lzu.vvsignin.compat

import org.junit.Assert.assertEquals
import org.junit.Test

class RomCompatTest {

    @Test
    fun detectsAllMajorDomesticAndroidOemsAccurately() {
        assertEquals(RomFamily.XIAOMI, RomCompatHelper.detectRomFamily("Xiaomi", "Redmi", "OS2.0"))
        assertEquals(RomFamily.OPPO_ONEPLUS, RomCompatHelper.detectRomFamily("OnePlus", "OnePlus", "PLK110_15.0"))
        assertEquals(RomFamily.OPPO_ONEPLUS, RomCompatHelper.detectRomFamily("OPPO", "realme", "ColorOS"))
        assertEquals(RomFamily.VIVO, RomCompatHelper.detectRomFamily("vivo", "iQOO", "OriginOS 5"))
        assertEquals(RomFamily.HUAWEI, RomCompatHelper.detectRomFamily("HUAWEI", "HUAWEI", "HarmonyOS 4.2"))
        assertEquals(RomFamily.HONOR, RomCompatHelper.detectRomFamily("HONOR", "HONOR", "MagicOS 9.0"))
        assertEquals(RomFamily.MEIZU, RomCompatHelper.detectRomFamily("Meizu", "meizu", "Flyme 11"))
        assertEquals(RomFamily.SAMSUNG, RomCompatHelper.detectRomFamily("samsung", "samsung", "OneUI"))
        assertEquals(RomFamily.GENERIC, RomCompatHelper.detectRomFamily("Google", "Pixel", "AP2A"))
    }
}
