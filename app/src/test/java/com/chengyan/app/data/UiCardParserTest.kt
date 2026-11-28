package com.chengyan.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ui-card 协议解析单测：围栏摘除 + 各类型 JSON → Card。 */
class UiCardParserTest {

    @Test fun noteCard() {
        val text = "前置说明\n```ui-card\n{\"type\":\"note\",\"title\":\"提示\",\"body\":\"正文\"}\n```\n后续"
        val (clean, cards) = UiCardParser.parse(text)
        assertEquals(1, cards.size)
        assertEquals(UiCardParser.Kind.NOTE, cards[0].kind)
        assertEquals("提示", cards[0].title)
        assertEquals("正文", cards[0].body)
        assertTrue(!clean.contains("ui-card"))
        assertTrue(clean.contains("前置说明") && clean.contains("后续"))
    }

    @Test fun listCard() {
        val text = "```ui-card\n{\"type\":\"list\",\"items\":[\"一\",\"二\",\"三\"]}\n```"
        val (_, cards) = UiCardParser.parse(text)
        assertEquals(3, cards[0].items.size)
        assertEquals("二", cards[0].items[1])
    }

    @Test fun kvCard() {
        val text = "```ui-card\n{\"type\":\"kv\",\"data\":{\"CPU\":\"8核\",\"内存\":\"12G\"}}\n```"
        val (_, cards) = UiCardParser.parse(text)
        assertEquals(UiCardParser.Kind.KV, cards[0].kind)
        assertEquals("8核", cards[0].kv["CPU"])
    }

    @Test fun noCard() {
        val (clean, cards) = UiCardParser.parse("普通回复，没有卡片")
        assertEquals(0, cards.size)
        assertEquals("普通回复，没有卡片", clean)
    }

    /**
     * 坏 JSON 不得渲染成卡片，但**也不能从正文里消失**。
     *
     * v1.9.39 行为变更：旧实现无论解析成败都把围栏整块 replace 掉，模型给出畸形 JSON 时
     * 卡片没渲染 + 原文也没了 → 用户看到一片空白。现在失败块原样保留，
     * 由 Markdown 当普通代码块显示（用户和模型都能看到真实内容）。
     */
    @Test fun malformedJsonIgnored() {
        val (clean, cards) = UiCardParser.parse("```ui-card\nnot json\n```")
        assertEquals(0, cards.size)
        assertTrue("解析失败的围栏必须原样保留，否则正文会出现空白洞", clean.contains("not json"))
    }

    /** 合法卡片仍要摘除围栏（不重复显示 JSON）。 */
    @Test fun validCardRemoved() {
        val (clean, cards) = UiCardParser.parse("前文\n```ui-card\n{\"type\":\"note\",\"body\":\"hi\"}\n```\n后文")
        assertEquals(1, cards.size)
        assertFalse(clean.contains("ui-card"))
        assertTrue(clean.contains("前文") && clean.contains("后文"))
    }

    /** 同一段里一块合法一块畸形：只摘合法的，畸形块留住。 */
    @Test fun mixedBlocksKeepBrokenOne() {
        val (clean, cards) = UiCardParser.parse(
            "```ui-card\n{\"type\":\"note\",\"body\":\"ok\"}\n```\n```ui-card\n{bad}\n```"
        )
        assertEquals(1, cards.size)
        assertFalse(clean.contains("\"body\":\"ok\""))
        assertTrue(clean.contains("{bad}"))
    }
}
