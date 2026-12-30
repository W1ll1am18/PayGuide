package io.github.w1ll1am18.paymentssimulator.bus.records;

public record AuthoriseReply(Long authorisationId, boolean approved, String declineReason) {}
