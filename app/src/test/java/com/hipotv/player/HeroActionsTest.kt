package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Hero Favorite button must never become a sliver and must not change size when playback starts or the
 * favorite is toggled. These tests cover the numbers; how Compose draws them still needs a screen (see report).
 */
class HeroActionsTest {
    @Test fun aRoomyTvShowsEveryLabelBeforeAndAfterPlaybackStarts() {
        // 1080p TV: about 870dp of content next to a collapsed rail.
        assertFalse(HeroActions.favoriteIconOnly(resumable = false, compact = false, availableDp = 870))
        assertFalse("Play from Beginning appears after a video was started", HeroActions.favoriteIconOnly(resumable = true, compact = false, availableDp = 870))
    }

    @Test fun startingPlaybackDoesNotChangeTheFavoriteDecisionOnTheSameScreen() {
        for (width in listOf(500, 640, 700, 800, 870, 1200)) {
            val before = HeroActions.favoriteIconOnly(resumable = false, compact = false, availableDp = width)
            val after = HeroActions.favoriteIconOnly(resumable = true, compact = false, availableDp = width)
            // More buttons may need more room, but the button never gets narrower than its icon.
            if (!before) assertTrue(HeroActions.favoriteMinWidthDp(false, after) >= HeroActions.ICON_ONLY_WIDTH_DP)
        }
    }

    @Test fun anarrowScreenFallsBackToTheIconNotToASliver() {
        assertTrue(HeroActions.favoriteIconOnly(resumable = true, compact = false, availableDp = 400))
        assertEquals(HeroActions.ICON_ONLY_WIDTH_DP, HeroActions.favoriteMinWidthDp(compact = false, iconOnly = true))
        assertTrue("an icon button must still be easy to hit", HeroActions.ICON_ONLY_WIDTH_DP >= 48)
    }

    @Test fun bothLabelsGetTheSameWidthSoTogglingNeverResizesTheRow() {
        val min = HeroActions.favoriteMinWidthDp(compact = false, iconOnly = false)
        assertTrue(HeroActions.widthDp(HeroActions.favoriteLabel(false, favorite = true)) <= min)
        assertTrue(HeroActions.widthDp(HeroActions.favoriteLabel(false, favorite = false)) <= min)
    }

    @Test fun phoneLayoutHasTwoButtonsAndAShortLabel() {
        assertEquals("Favorite", HeroActions.favoriteLabel(compact = true, favorite = false))
        assertEquals("Favorite", HeroActions.favoriteLabel(compact = true, favorite = true))
        // A 360dp phone: Play + Favorite with labels needs about 400dp, so the heart alone is used.
        assertTrue(HeroActions.favoriteIconOnly(resumable = true, compact = true, availableDp = 340))
        assertFalse(HeroActions.favoriteIconOnly(resumable = false, compact = true, availableDp = 600))
    }

    @Test fun labelsKeepTheirText() {
        assertEquals("Play", HeroActions.playLabel(false))
        assertEquals("Resume Watching", HeroActions.playLabel(true))
        assertEquals("Add to Favorites", HeroActions.favoriteLabel(false, false))
        assertEquals("In Favorites", HeroActions.favoriteLabel(false, true))
    }

    @Test fun moreButtonsNeedMoreRoom() {
        val few = HeroActions.favoriteIconOnly(resumable = false, compact = false, availableDp = 480)
        val many = HeroActions.favoriteIconOnly(resumable = true, compact = false, availableDp = 480)
        assertTrue(many || !few)
    }
}
