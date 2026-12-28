package io.github.w1ll1am18.paymentssimulator.bus.records;

import io.github.w1ll1am18.paymentssimulator.bus.enums.MessageType;
import io.github.w1ll1am18.paymentssimulator.bus.enums.Party;

import java.util.UUID;

/**
 * One message for one hop. The tap ID stays the same for the whole payment,
 * while from and to change at every hop.
 */
public record Message(UUID tapId, Party from, Party to, MessageType type, Object details) {

    /** Answers this message: same tap ID, with from and to swapped. */
    public Message reply(MessageType type, Object details) {
        return new Message(tapId, to, from, type, details);
    }
}