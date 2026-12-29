package com.cwq.project_aicodingstation.app.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AppTitlesTest {
    @Test
    void placeholderUsesTheSiteInsteadOfTheRawPrompt() {
        assertEquals("咖啡馆的官网", AppTitles.placeholder("做一家咖啡馆的官网，店名叫山岚，首屏放照片。"));
        assertEquals("设计师作品集网站", AppTitles.placeholder("轻松创建一个：设计师作品集网站，用于展示项目案例"));
        assertEquals("未命名网站", AppTitles.placeholder("x"));
        assertEquals("未命名网站", AppTitles.placeholder("  \n"));
    }

    @Test
    void generatedTitleKeepsChineseNamesAndRejectsCodes() {
        assertEquals("山岚咖啡馆", AppTitles.generated("「山岚咖啡馆」"));
        assertEquals("山岚咖啡馆官网", AppTitles.generated("山岚咖啡馆官网\n说明"));
        assertEquals("", AppTitles.generated("team-facts"));
        assertEquals("", AppTitles.generated("对比-team-cafe"));
        assertEquals("", AppTitles.generated("cafe"));
        assertEquals("", AppTitles.generated("好"));
    }
}
