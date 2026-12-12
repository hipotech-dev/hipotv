package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeroTitleTest {
    private val width = 480f

    @Test fun shortTitleKeepsTheLargeSize() {
        assertEquals(38, HeroTitle.fit(20, width, compact = false).sizeSp)
    }

    @Test fun aLongTitleShrinksUntilItFitsInFourLines() {
        val title = "DJ Maphorisa, XDuppy, Sean1401 - Ngibolekeni ft. Leemckrazy, Scotts Maphuma, Madumane".length
        val fit = HeroTitle.fit(title, width, compact = false)
        assertTrue(fit.sizeSp < 38)
        assertTrue(HeroTitle.linesNeeded(title, width, fit.sizeSp) <= fit.maxLines)
    }

    @Test fun everyTitleUpToThreeHundredCharactersShowsInFull() {
        for (length in 1..300) {
            val fit = HeroTitle.fit(length, width, compact = false)
            assertTrue("length $length", HeroTitle.linesNeeded(length, width, fit.sizeSp) <= fit.maxLines)
        }
    }

    @Test fun theLargestSizeThatFitsIsChosen() {
        val fit = HeroTitle.fit(85, width, compact = false)
        val larger = listOf(38, 34, 30, 26, 22, 18).filter { it > fit.sizeSp }
        assertTrue(larger.isNotEmpty())
        assertTrue(larger.all { HeroTitle.linesNeeded(85, width, it) > fit.maxLines })
    }

    @Test fun aNarrowerColumnNeverGetsALargerSize() {
        val wide = HeroTitle.fit(80, 600f, compact = false).sizeSp
        val narrow = HeroTitle.fit(80, 300f, compact = false).sizeSp
        assertTrue(narrow <= wide)
    }

    @Test fun anAbsurdTitleIsLimitedToTheHardMaximum() {
        val fit = HeroTitle.fit(5000, width, compact = false)
        assertEquals(HeroTitle.HARD_MAX_LINES, fit.maxLines)
    }

    @Test fun compactUsesSmallerTypeAndThreeLines() {
        val fit = HeroTitle.fit(10, 320f, compact = true)
        assertEquals(24, fit.sizeSp)
        assertEquals(3, fit.maxLines)
    }

    @Test fun emptyTitleNeedsOneLineAndNeverDividesByZero() {
        assertEquals(1, HeroTitle.linesNeeded(0, 0f, 38))
        assertEquals(38, HeroTitle.fit(0, 0f, compact = false).sizeSp)
    }
}
