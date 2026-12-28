package io.github.w1ll1am18.paymentssimulator.issuer.records;

import io.github.w1ll1am18.paymentssimulator.issuer.enums.HoldOutcome;

public record HoldResult(long authorisationId, HoldOutcome status) {}
