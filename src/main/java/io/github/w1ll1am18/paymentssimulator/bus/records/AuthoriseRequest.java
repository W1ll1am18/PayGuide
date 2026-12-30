package io.github.w1ll1am18.paymentssimulator.bus.records;

import java.math.BigDecimal;

public record AuthoriseRequest(String cardNumber, BigDecimal amount, String merchant) {}

