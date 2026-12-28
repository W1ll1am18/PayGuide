package io.github.w1ll1am18.paymentssimulator.bus;

import io.github.w1ll1am18.paymentssimulator.bus.enums.Party;
import io.github.w1ll1am18.paymentssimulator.bus.exceptions.NoReplyException;
import io.github.w1ll1am18.paymentssimulator.bus.records.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/** Carries messages between the parties. Decision 7. */
@Component
public class MessageBus {

    private static final Logger log = LoggerFactory.getLogger(MessageBus.class);

    /** Who is waiting for a reply, and for which tap. */
    private record Waiting(UUID tapId, Party party) {}

    /** What each party does when a message arrives for it. */
    private final Map<Party, Function<Message, Message>> handlers = new ConcurrentHashMap<>();

    /** An empty box for each reply we're still waiting for. */
    private final Map<Waiting, CompletableFuture<Message>> waiting = new ConcurrentHashMap<>();

    /** Every delivery runs on its own thread, so each party gets its own transaction. */
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

    /** "When a message comes for me, run this." Each party calls it once at startup. */
    public void register(Party party, Function<Message, Message> handler) {
        if (handlers.putIfAbsent(party, handler) != null) {
            throw new IllegalStateException(party + " is already registered");
        }
    }

    /** Sends a request and waits for the reply, or gives up after the timeout. */
    public Message request(Message request, Duration timeout) {
        var handler = handlers.get(request.to());
        if (handler == null) {
            throw new IllegalStateException(request.to() + " is not registered");
        }

        var key = new Waiting(request.tapId(), request.from());
        var box = new CompletableFuture<Message>();
        if (waiting.putIfAbsent(key, box) != null) {
            throw new IllegalStateException(request.from() + " is already waiting on tap " + request.tapId());
        }

        try {
            threads.submit(() -> deliverRequest(request, handler));
            return box.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new NoReplyException(request, timeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for a reply", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("could not read the reply", e);
        } finally {
            waiting.remove(key);
        }
    }

    private void deliverRequest(Message request, Function<Message, Message> handler) {
        Message reply;
        try {
            reply = handler.apply(request);
        } catch (RuntimeException e) {
            // The sender can't see inside another bank. All it notices is silence.
            log.error("{} failed on tap {}, so no reply was sent", request.to(), request.tapId(), e);
            return;
        }
        deliverReply(reply);
    }

    private void deliverReply(Message reply) {
        var box = waiting.get(new Waiting(reply.tapId(), reply.to()));
        if (box == null) {
            log.warn("late reply for tap {}: {} already gave up", reply.tapId(), reply.to());
            return;
        }
        box.complete(reply);
    }
}