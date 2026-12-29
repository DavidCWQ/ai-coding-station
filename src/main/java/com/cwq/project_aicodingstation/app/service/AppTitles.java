package com.cwq.project_aicodingstation.app.service;

import java.util.regex.Pattern;

/** 应用名先用需求里的短名占位，模型标题合格后再替换。 */
public final class AppTitles {
    private static final Pattern PREFIX = Pattern.compile(
            "^(?:请|帮我|麻烦)?(?:轻松)?(?:创建|做|生成|设计)(?:一个|一家|一份)?[：:，,\\s]*");
    private static final Pattern BREAK = Pattern.compile("[，,。！？!?；;\\n]");
    private static final Pattern NOISE = Pattern.compile("[\\p{P}\\p{S}\\s]+");

    private AppTitles() {}

    public static String placeholder(String prompt) {
        String text = prompt == null ? "" : prompt.strip().replace('\r', ' ').replace('\n', ' ');
        text = PREFIX.matcher(text).replaceFirst("").strip();
        var clause = BREAK.split(text, 2);
        String head = NOISE.matcher(clause[0]).replaceAll("");
        if (head.length() > 12) head = head.substring(0, 12);
        return head.length() < 2 ? "未命名网站" : head;
    }

    /** 不合格时返回空串，调用方保留占位名。 */
    public static String generated(String raw) {
        if (raw == null) return "";
        String title = raw.strip();
        int lineBreak = title.indexOf('\n');
        if (lineBreak >= 0) title = title.substring(0, lineBreak).strip();
        title = title.replaceAll("^[\"'「」『』]+|[\"'「」『』。！？!?，,]+$", "");
        title = NOISE.matcher(title).replaceAll("");
        if (title.length() > 12) title = title.substring(0, 12);
        if (title.length() < 2 || title.equals("未命名网站")) return "";
        boolean han = title.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
        // 测试代号和英文编号不当作网站标题。
        return han && !title.matches(".*[A-Za-z]{2,}.*") ? title : "";
    }
}
