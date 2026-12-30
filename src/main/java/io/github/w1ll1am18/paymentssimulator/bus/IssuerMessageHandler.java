package io.github.w1ll1am18.paymentssimulator.bus;

import io.github.w1ll1am18.paymentssimulator.bus.enums.Party;
import io.github.w1ll1am18.paymentssimulator.bus.records.Message;
import io.github.w1ll1am18.paymentssimulator.issuer.IssuerService;
import org.springframework.stereotype.Component;

@Component
class IssuerMessageHandler {

    private final IssuerService issuer;

    IssuerMessageHandler(MessageBus bus, IssuerService issuer) {
        this.issuer = issuer;
        bus.register(Party.NAP, this::handle);
    }

    private Message handle(Message message) {
        // 1. take the AuthoriseRequest out of message.details()
        // 2. call issuer.authorise(...) with what's inside it
        // 3. turn the result into an AuthoriseReply
        // 4. send it back with message.reply(...)
        return null;
    }
}
