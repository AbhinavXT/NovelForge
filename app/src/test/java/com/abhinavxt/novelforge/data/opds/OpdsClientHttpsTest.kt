package com.abhinavxt.novelforge.data.opds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class OpdsClientHttpsTest {
    private val catalog = OpdsCatalog("1", "Home", "https://books.example.com/opds", "me", "secret")

    @Test fun httpsSameHostSendsCredentials() {
        val r = OpdsClient().request(catalog, "https://books.example.com/opds?page=2")
        assertNotNull(r.header("Authorization"))
    }

    @Test fun httpsOtherHostSendsNoCredentials() {
        assertNull(OpdsClient().request(catalog, "https://cdn.example.net/x").header("Authorization"))
    }

    @Test fun httpSameHostIsRefusedSoNoPasswordGoesInCleartext() {
        try {
            OpdsClient().request(catalog, "http://books.example.com/opds?page=2")
            fail("expected refusal")
        } catch (e: OpdsException) {
            assertEquals(true, e.message!!.contains("https"))
        }
    }
}
