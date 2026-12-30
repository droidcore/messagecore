package com.droidcore.messagecore

import org.junit.Assert.assertEquals
import org.junit.Test

class DecodeTest {
    @Test fun utf8SubjectStoredAsLatin1() = assertEquals("Olá 👋", Store.decode(String("Olá 👋".toByteArray(), Charsets.ISO_8859_1), 106))
    @Test fun plainTextIsLeftAlone() = assertEquals("Olá", Store.decode("Olá", 0))
    @Test fun alreadyDecodedTextIsLeftAlone() = assertEquals("Olá", Store.decode("Olá", 106))
    @Test fun nothing() = assertEquals("", Store.decode(null, 106))
}
