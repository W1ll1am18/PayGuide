package io.github.w1ll1am18.paymentssimulator.issuer.records;

import io.github.w1ll1am18.paymentssimulator.issuer.enums.AuthorisationStatus;

// id is null when nothing was saved meaning unknown card
public record AuthorisationResult(Long id, AuthorisationStatus status, String declineReason) {}
