package com.hipotv.player

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackFailureTest {
    @Test fun missingOrRefusedFileIsUnavailable() {
        assertEquals(PlaybackFailure.FILE_UNAVAILABLE, PlaybackFailure.classify(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
        assertEquals(PlaybackFailure.FILE_UNAVAILABLE, PlaybackFailure.classify(PlaybackException.ERROR_CODE_IO_NO_PERMISSION))
    }

    @Test fun otherReadErrorsAreReadFailures() {
        assertEquals(PlaybackFailure.READ_FAILED, PlaybackException.ERROR_CODE_IO_UNSPECIFIED.let(PlaybackFailure::classify))
        assertEquals(PlaybackFailure.READ_FAILED, PlaybackFailure.classify(2999))
    }

    @Test fun containerErrorsMeanDamagedOrUnsupportedFile() {
        assertEquals(PlaybackFailure.DAMAGED_OR_UNSUPPORTED_FILE, PlaybackFailure.classify(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))
        assertEquals(PlaybackFailure.DAMAGED_OR_UNSUPPORTED_FILE, PlaybackFailure.classify(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
    }

    @Test fun decoderErrorsAreSeparated() {
        assertEquals(PlaybackFailure.FORMAT_NOT_SUPPORTED, PlaybackFailure.classify(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        assertEquals(PlaybackFailure.FORMAT_TOO_DEMANDING, PlaybackFailure.classify(PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES))
        assertEquals(PlaybackFailure.DECODER_PROBLEM, PlaybackFailure.classify(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertEquals(PlaybackFailure.DECODER_PROBLEM, PlaybackFailure.classify(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
    }

    @Test fun audioSinkErrors() {
        assertEquals(PlaybackFailure.AUDIO_OUTPUT, PlaybackFailure.classify(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
    }

    @Test fun unknownCodesAreUnknown() {
        assertEquals(PlaybackFailure.UNKNOWN, PlaybackFailure.classify(PlaybackException.ERROR_CODE_UNSPECIFIED))
        assertEquals(PlaybackFailure.UNKNOWN, PlaybackFailure.classify(1000))
    }

    @Test fun knownUnsupportedCodecWinsOverTheReportedCode() {
        assertEquals(PlaybackFailure.FORMAT_NOT_SUPPORTED, PlaybackFailure.classify(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, true))
    }

    @Test fun messageCarriesTheCodeNameExceptForTheKnownCodecCase() {
        assertTrue(PlaybackFailure.READ_FAILED.message("ERROR_CODE_IO_UNSPECIFIED").endsWith("(ERROR_CODE_IO_UNSPECIFIED)"))
        assertFalse(PlaybackFailure.FORMAT_NOT_SUPPORTED.message("X").contains("X"))
    }
}
