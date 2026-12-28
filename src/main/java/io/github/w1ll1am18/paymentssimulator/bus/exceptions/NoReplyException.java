package io.github.w1ll1am18.paymentssimulator.bus.exceptions;

import io.github.w1ll1am18.paymentssimulator.bus.records.Message;

import java.time.Duration;

/** The sender timed out. It does NOT mean nothing happened at the other party. */
public class NoReplyException extends RuntimeException {

    public NoReplyException(Message request, Duration timeout) {
        super("no reply from %s to %s within %d ms (tap %s)"
                .formatted(request.to(), request.from(), timeout.toMillis(), request.tapId()));
    }
}