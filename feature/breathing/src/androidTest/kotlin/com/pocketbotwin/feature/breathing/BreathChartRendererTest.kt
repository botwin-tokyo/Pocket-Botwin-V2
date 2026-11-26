package com.pocketbotwin.feature.breathing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BreathChartRendererTest {
    @Test fun backgroundCannotEraseControlsOrOtherReportSections() {
        val bitmap=Bitmap.createBitmap(800,1000,Bitmap.Config.ARGB_8888)
        try {
            val canvas=Canvas(bitmap);canvas.drawColor(Color.MAGENTA)
            canvas.save();canvas.translate(100f,300f)
            BreathChartRenderer.draw(canvas,600f,400f,emptyList(),true,background=Color.BLACK,foreground=Color.WHITE)
            canvas.restore()
            assertEquals(Color.MAGENTA,bitmap.getPixel(200,100))
            assertEquals(Color.MAGENTA,bitmap.getPixel(50,400))
            assertEquals(Color.MAGENTA,bitmap.getPixel(200,800))
            assertEquals(Color.BLACK,bitmap.getPixel(110,310))
        } finally {bitmap.recycle()}
    }
}
