package com.example.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** "Request Permission": Android's settings open only when Android did not show its own question. */
class PermissionPromptTest {
    private fun notShown(before: Boolean, after: Boolean, ms: Long) =
        PermissionPrompt().apply { asked(before, 5_000L) }.wasNotShown(after, 5_000L + ms)

    @Test fun onlyAnInstantNo_withoutAnyWindow_counts() {
        assertEquals("refused twice before", true, notShown(before = false, after = false, ms = 80))
        assertEquals("the first real no", false, notShown(before = false, after = true, ms = 80))
        assertEquals("the second real no", false, notShown(before = true, after = false, ms = 80))
        assertEquals("the window was waved away", false, notShown(before = false, after = false, ms = 2_500))
    }

    @Test fun notAskedAtAll_isNotAnInstantNo() = assertEquals(false, PermissionPrompt().wasNotShown(false, 100L))
}
