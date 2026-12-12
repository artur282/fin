package com.artur282.fin

import com.artur282.fin.domain.BaseUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BaseUrlTest {

    @Test
    fun trimsTrailingSlashesAndSpaces() {
        assertEquals("http://10.0.2.2:8000", BaseUrl.normalize("http://10.0.2.2:8000/"))
        assertEquals("https://api.example.com/api", BaseUrl.normalize("  https://api.example.com/api/  "))
    }

    @Test
    fun keepsTheSchemeCase() {
        assertEquals("HTTP://Host:8000", BaseUrl.normalize("HTTP://Host:8000"))
    }

    @Test
    fun rejectsMissingSchemes() {
        assertNull(BaseUrl.normalize("10.0.2.2:8000"))
        assertNull(BaseUrl.normalize("ftp://example.com"))
    }

    @Test
    fun rejectsEmptyOrHostlessValues() {
        assertNull(BaseUrl.normalize(""))
        assertNull(BaseUrl.normalize("   "))
        assertNull(BaseUrl.normalize("https://"))
        assertNull(BaseUrl.normalize("http://"))
    }
}
