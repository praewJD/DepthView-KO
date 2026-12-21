package com.teleteh.xplayer2.player

import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.Charset

class KoreanSubtitleTextTest {
    private val source="1\n00:00:01,000 --> 00:00:03,000\n안녕하세요\n\n2\n00:00:02,500 --> 00:00:04,000\n{\\an8}반갑습니다\n"
    @Test fun encodingsAndSrt() {
        for (encoding in listOf("UTF-8","MS949","EUC-KR","UTF-16LE","UTF-16BE")) {
            val parsed=KoreanSubtitleText.parse(source.toByteArray(Charset.forName(encoding)))
            assertEquals(2,parsed.lines.size);assertEquals("안녕하세요",parsed.lines[0].text)
            assertEquals("반갑습니다",parsed.lines[1].text);assertTrue(parsed.lines[1].top)
        }
    }
    @Test fun timingAndOverlap() {
        val p=KoreanSubtitleText.parse(source.toByteArray())
        val t=KoreanSubtitleText.Timeline(p.lines)
        assertEquals(2,t.at(2700,0).size)
        assertEquals(0,t.at(1000,100).size)
        assertEquals(1,t.at(900,-100).size)
        assertEquals(0,t.at(4000,0).size)
    }
    @Test fun koreanSamiAndClear() {
        val sami="<SAMI><BODY><SYNC Start=1000><P Class=ENCC>Hello<P Class=KRCC>안녕<br>오빠<SYNC Start=3000><P Class=KRCC>&nbsp;</BODY></SAMI>"
        val p=KoreanSubtitleText.parse(sami.toByteArray(Charset.forName("MS949")))
        assertEquals(1,p.lines.size);assertEquals("안녕\n오빠",p.lines[0].text);assertEquals(3000L,p.lines[0].until)
    }
    @Test(expected=IllegalArgumentException::class) fun rejectsInvalid() {KoreanSubtitleText.parse("hello".toByteArray())}
}
