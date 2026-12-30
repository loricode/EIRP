package com.eirp.operations.adapter.persistence;

import com.eirp.operations.application.FailureStore.Page;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Páginas del más reciente al más antiguo. Cada una continúa desde la última fila leída, no desde una posición:
 * las filas que llegan entretanto no desplazan a las demás.
 */
final class Pages {

    private Pages() {}

    /** {@code select}, {@code cursor} y las columnas de {@code filters} son texto fijo del código, nunca datos de una petición. */
    static <T> Page<T> query(
            JdbcClient jdbc,
            String select,
            String cursor,
            Map<String, String> filters,
            Long before,
            int limit,
            RowMapper<T> mapper) {
        List<String> conditions = new ArrayList<>();
        Map<String, Object> params = new HashMap<>();
        filters.forEach((column, value) -> {
            if (value != null) {
                conditions.add(column + " = :" + column);
                params.put(column, value);
            }
        });
        if (before != null) {
            conditions.add(cursor + " < :before");
            params.put("before", before);
        }
        String where = conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
        List<Long> cursors = new ArrayList<>();
        // Una fila de más indica si hay otra página.
        List<T> rows = jdbc.sql(select + where + " ORDER BY " + cursor + " DESC")
                .params(params)
                .withMaxRows(limit + 1)
                .query((rs, row) -> {
                    cursors.add(rs.getLong(cursor));
                    return mapper.mapRow(rs, row);
                })
                .list();
        return rows.size() <= limit
                ? new Page<>(rows, null)
                : new Page<>(List.copyOf(rows.subList(0, limit)), cursors.get(limit - 1));
    }
}
