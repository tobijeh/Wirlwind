package org.wirl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatMarkupTest {
    private val whatsapp = ChatMarkup.forApp("com.whatsapp")!!
    private val discord = ChatMarkup.forApp("com.discord")!!

    @Test fun onlyChatAppsWithSymbolsGetThem() {
        assertNull(ChatMarkup.forApp("com.google.android.gm"))
        assertNull(ChatMarkup.forApp(null))
    }

    @Test fun whatsAppSymbolsAreReadAsTagsAndWrittenBack() {
        assertEquals("Meet on <b>Thursday</b> at <i>3</i>", ChatMarkup.toTags("Meet on *Thursday* at _3_", whatsapp))
        assertEquals("Meet on *Thursday* at _3_", ChatMarkup.fromTags("Meet on <b>Thursday</b> at <i>3</i>", whatsapp))
        // WhatsApp has no underline: the words stay, plain.
        assertEquals("tell Sam", ChatMarkup.fromTags("tell <u>Sam</u>", whatsapp))
    }

    @Test fun symbolsInsideWordsAndSumsAreLeftAlone() {
        assertEquals("my_file_name and 2*3*4 and a * b", ChatMarkup.toTags("my_file_name and 2*3*4 and a * b", whatsapp))
        assertEquals("email me at first_last@mail.com", ChatMarkup.toTags("email me at first_last@mail.com", whatsapp))
    }

    @Test fun discordReadsDoubleStarsAsBoldBeforeSingleAsItalics() {
        assertEquals("<b>big</b> and <i>slanted</i> and <u>lined</u>", ChatMarkup.toTags("**big** and *slanted* and __lined__", discord))
        assertEquals("**big** and *slanted* and __lined__", ChatMarkup.fromTags("<b>big</b> and <i>slanted</i> and <u>lined</u>", discord))
    }
}
