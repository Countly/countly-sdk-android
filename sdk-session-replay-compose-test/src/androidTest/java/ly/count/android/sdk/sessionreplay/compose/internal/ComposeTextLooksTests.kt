package ly.count.android.sdk.sessionreplay.compose.internal

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert
import org.junit.Test
import org.junit.runner.RunWith

/** The font size a text style states of itself */
@RunWith(AndroidJUnit4::class)
class ComposeTextLooksTests {
    @Test
    fun statedSize_isReadFromTheStyle() {
        Assert.assertEquals(16f, ComposeTextLooks.statedSizeSp("TextStyle(color=Color(0.0, 0.0, 0.0, 1.0, sRGB IEC61966-2.1), brush=null, alpha=NaN, fontSize=16.0.sp, fontWeight=FontWeight(weight=400))"), 0f)
        Assert.assertEquals(22.5f, ComposeTextLooks.statedSizeSp("TextStyle(fontSize=22.5.sp, letterSpacing=0.5.sp)"), 0f)
    }

    @Test
    fun statedSize_isZeroWithoutASizeInSp() {
        Assert.assertEquals(0f, ComposeTextLooks.statedSizeSp("TextStyle(fontSize=Unspecified, fontWeight=null, letterSpacing=0.5.sp)"), 0f)
        Assert.assertEquals(0f, ComposeTextLooks.statedSizeSp("TextStyle(fontSize=1.5.em)"), 0f)
        Assert.assertEquals(0f, ComposeTextLooks.statedSizeSp("TextStyle(fontSize=0.0.sp)"), 0f)
        Assert.assertEquals(0f, ComposeTextLooks.statedSizeSp(""), 0f)
    }
}
