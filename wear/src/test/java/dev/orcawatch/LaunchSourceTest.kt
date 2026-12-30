package dev.orcawatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchSourceTest {
    @Test
    fun assistantLaunchesStartListening() {
        assertEquals(LaunchSource.ASSIST, LaunchSource.fromAction("android.intent.action.ASSIST"))
        assertEquals(LaunchSource.VOICE_COMMAND, LaunchSource.fromAction("android.intent.action.VOICE_COMMAND"))
        assertTrue(LaunchSource.ASSIST.startsListening)
        assertTrue(LaunchSource.VOICE_COMMAND.startsListening)
    }

    @Test
    fun iconAndUnknownLaunchesKeepTheMicClosed() {
        for (action in listOf("android.intent.action.MAIN", "something.else", null)) {
            assertEquals(LaunchSource.APP_ICON, LaunchSource.fromAction(action))
        }
        assertFalse(LaunchSource.APP_ICON.startsListening)
    }
}
