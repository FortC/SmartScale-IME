package com.srf.engine

import com.srf.engine.gif.Gif89aEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

class Gif89aEncoderTest {

    @Test
    fun testMultiFrameGifEncodesAndRoundTripsThroughImageIO() {
        val w = 64
        val h = 64
        val frame1 = IntArray(w * h) { idx ->
            val x = idx % w
            if (x < 32) 0xFFFF0000.toInt() else 0xFF0000FF.toInt()
        }
        val frame2 = IntArray(w * h) { idx ->
            val y = idx / w
            if (y < 32) 0xFF00FF00.toInt() else 0xFFFFFFFF.toInt()
        }

        val gifBytes = Gif89aEncoder.encode(
            listOf(
                Gif89aEncoder.Frame(w, h, frame1, delayMs = 300),
                Gif89aEncoder.Frame(w, h, frame2, delayMs = 300)
            )
        )

        // 验证 GIF89a 头与结束符 0x3B
        assertTrue(gifBytes.size > 100)
        assertEquals("GIF89a", String(gifBytes, 0, 6, Charsets.US_ASCII))
        assertEquals(0x3B.toByte(), gifBytes.last())

        // 通过 JDK 标准 ImageIO 完整解码全部帧，严格验证 LZW 比特流 100% 合法
        val readers = ImageIO.getImageReadersByFormatName("gif")
        assertTrue(readers.hasNext())
        val reader = readers.next()
        ImageIO.createImageInputStream(ByteArrayInputStream(gifBytes)).use { iis ->
            reader.input = iis
            val numFrames = reader.getNumImages(true)
            assertEquals("Expected 2 decoded animated frames", 2, numFrames)

            val img0 = reader.read(0)
            val img1 = reader.read(1)
            assertNotNull(img0)
            assertNotNull(img1)
            assertEquals(w, img0.width)
            assertEquals(h, img0.height)

            // 验证第 1 帧左侧红色、右侧蓝色
            val leftPixel = img0.getRGB(8, 32)
            assertTrue("Left pixel should be red", ((leftPixel ushr 16) and 0xFF) > 220 && (leftPixel and 0xFF) < 30)
            val rightPixel = img0.getRGB(48, 32)
            assertTrue("Right pixel should be blue", (rightPixel and 0xFF) > 220 && ((rightPixel ushr 16) and 0xFF) < 30)

            // 验证第 2 帧顶部绿色
            val topPixel = img1.getRGB(32, 8)
            assertTrue("Top pixel of frame 2 should be green", ((topPixel ushr 8) and 0xFF) > 220)
        }
    }
}
