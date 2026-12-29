package com.eirp.orders.domain;

import java.util.List;

/** Lo que pide el cliente, todavía sin validar: cualquier valor puede faltar. */
public record OrderDraft(String customerId, List<Line> lines) {

    public record Line(String sku, Integer quantity) {}
}
