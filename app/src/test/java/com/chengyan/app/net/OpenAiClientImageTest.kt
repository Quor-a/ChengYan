package com.chengyan.app.net

import org.junit.Assert.*
import org.junit.Test

/** 回归：工具截图必须按真实 MIME 发给模型，不能写死 jpeg（否则模型看到一片黑）。 */
class OpenAiClientImageTest {

    @Test
    fun pngBase64UsesPngMime() {
        assertTrue(OpenAiClient().imageDataUrl("iVBORw0KGgoAAAANSUhEUg").startsWith("data:image/png;base64,"))
    }

    @Test
    fun jpegBase64UsesJpegMime() {
        assertTrue(OpenAiClient().imageDataUrl("/9j/4AAQSkZJRg").startsWith("data:image/jpeg;base64,"))
    }

    @Test
    fun gifAndWebpDetected() {
        assertTrue(OpenAiClient().imageDataUrl("R0lGODlhAQABAI").startsWith("data:image/gif;base64,"))
        assertTrue(OpenAiClient().imageDataUrl("UklGRiQAAABXRUJQV").startsWith("data:image/webp;base64,"))
    }

    @Test
    fun unknownDefaultsToPng() {
        assertTrue(OpenAiClient().imageDataUrl("AAAA").startsWith("data:image/png;base64,"))
    }
}
