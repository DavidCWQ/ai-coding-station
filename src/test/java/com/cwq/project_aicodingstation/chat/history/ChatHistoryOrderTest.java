package com.cwq.project_aicodingstation.chat.history;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChatHistoryOrderTest {
    private record Row(long id, LocalDateTime createTime, String role) {
    }

    @Test
    void sameSecondKeepsUserBeforeAssistant() {
        LocalDateTime sameSecond = LocalDateTime.of(2026, 12, 30, 14, 1, 11);
        List<Row> rows = new ArrayList<>(List.of(
                new Row(2L, sameSecond, "ai"),
                new Row(1L, sameSecond, "user")
        ));

        ChatHistoryOrder.ascending(rows, Row::createTime, Row::id);

        assertEquals(List.of("user", "ai"), rows.stream().map(Row::role).toList());
    }
}
