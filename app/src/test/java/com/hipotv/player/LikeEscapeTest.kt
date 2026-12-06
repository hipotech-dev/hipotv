package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Test

class LikeEscapeTest {
    @Test fun plainTextIsUnchanged() = assertEquals("primary|Movies/Action", Rules.likeEscape("primary|Movies/Action"))

    @Test fun wildcardsAreEscaped() {
        assertEquals("a\\%b\\_c", Rules.likeEscape("a%b_c"))
    }

    @Test fun theEscapeCharacterIsEscapedFirst() {
        // One backslash in the name becomes two, so it cannot swallow the next character.
        assertEquals("a\\\\b", Rules.likeEscape("a\\b"))
        assertEquals("\\\\\\%", Rules.likeEscape("\\%"))
    }

    @Test fun aFolderPatternMatchesOnlyItsChildren() {
        val like = Rules.likeEscape(Rules.videoId("USB-1", "TV/Show_1")) + "/%"
        assertEquals("usb-1|TV/Show\\_1/%", like)
    }
}
