package com.example.saga

import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.example.saga.ui.LocalPackFiles
import com.example.saga.ui.PackFiles
import com.example.saga.ui.SagaPicture
import com.example.saga.ui.decodePicture
import com.example.ui.freshMainDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SagaPictureTest {
    @get:Rule
    val rule = run { freshMainDispatcher(); createComposeRule() }

    @Test fun `a picture is decoded for the width it is shown at`() {
        val resources = ApplicationProvider.getApplicationContext<Application>().resources
        val small = decodePicture(resources, R.drawable.art_shade_fogling, 80)!!
        assertEquals("an eighth of 768 x 1024", 96 to 128, small.width to small.height)
        assertEquals("never blown up", 768, decodePicture(resources, R.drawable.art_shade_fogling, 5_000)!!.width)
    }

    @Test fun `its place is kept and its text is read out`() {
        rule.setContent { SagaPicture("art_shade_fogling", "The Fogling", Modifier.width(30.dp)) }
        rule.onNodeWithContentDescription("The Fogling").assertHeightIsEqualTo(40.dp)
    }

    @Test fun `no picture, no place`() {
        rule.setContent { SagaPicture("art_not_there", "Nothing") }
        rule.onNodeWithContentDescription("Nothing").assertDoesNotExist()
    }

    private fun showPackPicture(bytes: ByteArray?, asked: MutableList<String> = mutableListOf()) {
        val files = PackFiles(picture = { pack, path -> asked += "$pack $path"; bytes }, info = { null })
        rule.setContent {
            CompositionLocalProvider(LocalPackFiles provides files) { SagaPicture("moss_gate", "Gate", Modifier.width(30.dp), "moss") }
        }
        rule.waitForIdle()
    }

    @Test fun `a picture of a package comes from its file`() {
        val resources = ApplicationProvider.getApplicationContext<Application>().resources
        val asked = mutableListOf<String>()
        showPackPicture(resources.openRawResource(R.drawable.art_shade_fogling).use { it.readBytes() }, asked)
        rule.onNodeWithContentDescription("Gate").assertHeightIsEqualTo(40.dp)
        assertEquals(listOf("moss art/moss_gate.webp"), asked)
    }

    @Test fun `a picture of a package that is no picture leaves no place`() {
        showPackPicture(byteArrayOf(1, 2, 3))
        rule.onNodeWithContentDescription("Gate").assertDoesNotExist()
    }
}
