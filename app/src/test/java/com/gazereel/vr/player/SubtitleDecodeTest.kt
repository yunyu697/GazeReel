package com.gazereel.vr.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.5.0-alpha8：字幕编码识别的回归用例。
 *
 * 为什么必须有这几条：解码分支只靠肉眼在模拟器上看是验不干净的 ——
 * 「GBK 兜底」「BOM 优先」「UTF-16」三条路径彼此互斥，一次只能碰到一条，
 * 而线上最常见的事故恰恰是「某个编码它没认出来」，表现却是满屏乱码或整条轨消失。
 * 这里用 JVM 直接喂字节，四条路径各自钉死。
 */
class SubtitleDecodeTest {

    private val line = "第一句：中文应当正常显示"

    private fun srt(text: String) = "1\r\n00:00:01,000 --> 00:00:03,000\r\n$text\r\n"

    private fun firstText(cues: List<SubtitleCue>): String? = cues.firstOrNull()?.text

    @Test
    fun `GBK 字幕解出正确中文`() {
        val bytes = srt(line).toByteArray(charset("GBK"))
        // 前提：这段字节在严格 UTF-8 下确实解不开，否则测的不是兜底分支。
        assertThrowsUtf8(bytes)
        assertEquals(line, firstText(SubtitleParser.parse(bytes)))
    }

    @Test
    fun `GB18030 生僻字也能解`() {
        val text = "第二句：镕铄龘𠀀"
        val bytes = srt(text).toByteArray(charset("GB18030"))
        assertThrowsUtf8(bytes)
        assertEquals(text, firstText(SubtitleParser.parse(bytes)))
    }

    @Test
    fun `UTF-8 无 BOM 走严格解码`() {
        val bytes = srt(line).toByteArray(Charsets.UTF_8)
        assertEquals(line, firstText(SubtitleParser.parse(bytes)))
    }

    @Test
    fun `UTF-8 带 BOM 时 BOM 不进正文`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val bytes = bom + srt(line).toByteArray(Charsets.UTF_8)
        val first = firstText(SubtitleParser.parse(bytes))
        assertEquals(line, first)
        assertTrue("首字符不该是 U+FEFF", first!!.first() != '\uFEFF')
    }

    @Test
    fun `UTF-16LE 带 BOM 能解`() {
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val bytes = bom + srt(line).toByteArray(Charsets.UTF_16LE)
        assertEquals(line, firstText(SubtitleParser.parse(bytes)))
    }

    @Test
    fun `UTF-16BE 带 BOM 能解`() {
        val bom = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        val bytes = bom + srt(line).toByteArray(Charsets.UTF_16BE)
        assertEquals(line, firstText(SubtitleParser.parse(bytes)))
    }

    @Test
    fun `纯 ASCII 字幕不受编码分支影响`() {
        val bytes = srt("hello subtitle").toByteArray(Charsets.US_ASCII)
        assertEquals("hello subtitle", firstText(SubtitleParser.parse(bytes)))
    }

    /**
     * 关键前提：这批字节必须真的解不开 UTF-8 —— 否则「兜底」测试其实一直在走
     * 第一条路，看着绿、什么都没验到。用 JDK 的严格解码器复刻应用内判据。
     */
    private fun assertThrowsUtf8(bytes: ByteArray) {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        var threw = false
        try {
            decoder.decode(java.nio.ByteBuffer.wrap(bytes))
        } catch (e: Exception) {
            threw = true
        }
        assertTrue("这段测试字节其实是合法 UTF-8，测不到兜底分支", threw)
    }
}
