package io.github.w1ll1am18.paymentssimulator.bus;

import io.github.w1ll1am18.paymentssimulator.bus.exceptions.NoReplyException;
import io.github.w1ll1am18.paymentssimulator.bus.records.Message;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.github.w1ll1am18.paymentssimulator.bus.enums.MessageType.AUTHORISE_REPLY;
import static io.github.w1ll1am18.paymentssimulator.bus.enums.MessageType.AUTHORISE_REQUEST;
import static io.github.w1ll1am18.paymentssimulator.bus.enums.Party.EASTPAC;
import static io.github.w1ll1am18.paymentssimulator.bus.enums.Party.NAP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Only two parties, no database and no Spring. The card network joins later. */
class MessageBusTest {

    private static final Duration TWO_SECONDS = Duration.ofSeconds(2);

    private final MessageBus bus = new MessageBus();

    @Test
    void messageGoesThereAndBack() {
        bus.register(NAP, message -> message.reply(AUTHORISE_REPLY, "APPROVED"));
        var request = tap("Sam");

        var reply = bus.request(request, TWO_SECONDS);

        assertThat(reply).isEqualTo(
                new Message(request.tapId(), NAP, EASTPAC, AUTHORISE_REPLY, "APPROVED"));
    }

    @Test
    void repliesInTheWrongOrderStillReachTheRightTap() throws Exception {
        var samReachedNap = new CountDownLatch(1);
        var otherIsAnswered = new CountDownLatch(1);
        bus.register(NAP, message -> {
            if (message.details().equals("Sam")) {
                samReachedNap.countDown();
                await(otherIsAnswered);      // hold Sam's reply back until the other one is done
            }
            return message.reply(AUTHORISE_REPLY, "answer for " + message.details());
        });

        var sam = CompletableFuture.supplyAsync(() -> bus.request(tap("Sam"), TWO_SECONDS));
        await(samReachedNap);                // Sam is definitely first
        var other = bus.request(tap("Other"), TWO_SECONDS);
        otherIsAnswered.countDown();

        assertThat(other.details()).isEqualTo("answer for Other");
        assertThat(sam.get().details()).isEqualTo("answer for Sam");
    }

    @Test
    void senderGivesUpEvenThoughNapDidTheWork() {
        var napSavedTheHold = new AtomicBoolean();
        var testIsOver = new CountDownLatch(1);
        bus.register(NAP, message -> {
            napSavedTheHold.set(true);
            await(testIsOver);               // the reply never leaves NAP in time
            return message.reply(AUTHORISE_REPLY, "APPROVED");
        });

        assertThatThrownBy(() -> bus.request(tap("Sam"), Duration.ofMillis(200)))
                .isInstanceOf(NoReplyException.class);
        assertThat(napSavedTheHold).isTrue();

        testIsOver.countDown();
    }

    private static Message tap(String customer) {
        return new Message(UUID.randomUUID(), EASTPAC, NAP, AUTHORISE_REQUEST, customer);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}