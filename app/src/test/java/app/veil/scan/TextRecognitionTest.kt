package app.veil.scan

import org.junit.Assert.assertEquals
import org.junit.Test

class TextRecognitionTest {
    @Test fun cleanParagraphJoinsEnglishWrappedLinesAndHyphens() {
        val raw = "This is a trans-\nlation test across\nmultiple lines."
        assertEquals("This is a translation test across multiple lines.", TextRecognition.cleanParagraph(raw))
    }

    @Test fun cleanParagraphRemovesSpuriousSpacesBetweenCjkCharacters() {
        val raw = "欢 迎 使 用\n浏 览 器 ， 支 持 Veil 1.3 。"
        assertEquals("欢迎使用浏览器，支持 Veil 1.3。", TextRecognition.cleanParagraph(raw))
    }

    @Test fun cleanParagraphPreservesJapaneseAndKoreanSpacing() {
        assertEquals("こんにちは世界", TextRecognition.cleanParagraph("こんに ちは\n世界"))
        assertEquals("안녕 하세요 반갑습니다", TextRecognition.cleanParagraph("안녕 하세요\n반갑습니다"))
        assertEquals("Добро пожаловать", TextRecognition.cleanParagraph("Добро\nпожаловать"))
    }

    @Test fun sortByReadingOrderOrdersRowsTopToBottomAndLeftToRight() {
        data class Box(val label: String, val left: Float, val top: Float, val bottom: Float)
        val input = listOf(
            Box("row2-right", 400f, 120f, 160f),
            Box("row1-right", 380f, 24f, 64f),
            Box("row2-left", 40f, 118f, 158f),
            Box("row1-left", 30f, 20f, 60f),
        )
        val sorted = TextRecognition.sortByReadingOrder(input, { it.top }, { it.bottom }, { it.left })
        assertEquals(listOf("row1-left", "row1-right", "row2-left", "row2-right"), sorted.map { it.label })
    }
}
