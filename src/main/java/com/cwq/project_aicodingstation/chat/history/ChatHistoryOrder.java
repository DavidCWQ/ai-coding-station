package com.cwq.project_aicodingstation.chat.history;

import com.mybatisflex.core.query.QueryWrapper;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * 对话列表按创建时间、再按消息 id 排序。
 * 用户发言和 AI 回复经常落在同一秒，只按时间排时同一秒内的先后不稳定。
 */
public final class ChatHistoryOrder {
    private ChatHistoryOrder() {
    }

    public static void newestFirst(QueryWrapper query) {
        query.orderBy("create_time", false);
        query.orderBy("id", false);
    }

    public static <T> void ascending(List<T> rows, Function<T, LocalDateTime> createTime, Function<T, Long> id) {
        rows.sort(Comparator
                .comparing(createTime, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(id, Comparator.nullsLast(Comparator.naturalOrder())));
    }
}
