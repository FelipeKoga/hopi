import dev.koga.hopi.core.analytics.*;
import dev.koga.hopi.core.bridge.*;
import dev.koga.hopi.core.logs.*;
import dev.koga.hopi.core.store.HopiStore;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.Dispatchers;

/** Run in a fresh JVM against either version of hopi-core. See README.md. */
public class TailLifecycle {
    private static final int CYCLES = 12;

    private static class Client implements BridgeConnection {
        final ByteArrayInputStream commands;
        final CompletableFuture<Thread> hello = new CompletableFuture<>();
        Thread writer;
        volatile boolean disconnected;
        volatile int closed, lateWrites;
        volatile String unexpectedReply;

        Client(String command) {
            String input = "{\"cmd\":\"hello\"}\n{\"cmd\":\"" + command + "\",\"since\":0}\n";
            commands = new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8));
        }

        public int read(byte[] buffer) {
            int count = commands.read(buffer, 0, buffer.length);
            if (count < 0) {
                // The reader has processed the tail. Confirm the hello reached this client before EOF.
                try {
                    writer = hello.get(10, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
                disconnected = true;
            }
            return count;
        }

        public void write(byte[] bytes, int length) {
            if (disconnected) {
                lateWrites++;
                throw new IllegalStateException("disconnected");
            }
            String line = new String(bytes, 0, length, StandardCharsets.UTF_8);
            if (!line.contains("\"type\":\"hello\"")) unexpectedReply = line;
            hello.complete(Thread.currentThread());
        }

        public void shutdown() {}
        public void close() { closed++; }
    }

    private static void report(String phase, Object store, List<Client> clients) throws Exception {
        // One observation window for the entire group, including versions with stranded writers.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        for (Client client : clients) {
            long left = deadline - System.nanoTime();
            if (left > 0) TimeUnit.NANOSECONDS.timedJoin(client.writer, left);
            if (client.unexpectedReply != null) throw new AssertionError(client.unexpectedReply);
        }
        // Both the old and new stores can be measured without modifying either build.
        var field = store.getClass().getDeclaredField("listeners");
        field.setAccessible(true);
        int listeners = ((List<?>) field.get(store)).size();
        System.out.printf("%s clients=%d writers=%d listeners=%d closed=%d writesAfterEOF=%d%n",
                phase, clients.size(), clients.stream().filter(c -> c.writer.isAlive()).count(), listeners,
                clients.stream().mapToInt(c -> c.closed).sum(), clients.stream().mapToInt(c -> c.lateWrites).sum());
    }

    public static void main(String[] args) throws Exception {
        var events = new AnalyticsStore();
        var logs = new LogStore();
        AnalyticsHook.INSTANCE.register(new AnalyticsPipeline(events, false, new AnalyticsRedaction()));
        LogsHook.INSTANCE.register(new LogPipeline(logs, false, new LogRedaction()));
        var http = new HopiStore();
        var scope = CoroutineScopeKt.CoroutineScope(Dispatchers.getDefault());
        var info = new BridgeInfo("dev.koga.test", "jvm", null);
        try {
            for (String command : List.of("logs.tail", "events.tail")) {
                var clients = new ArrayList<Client>();
                for (int i = 0; i < CYCLES; i++) {
                    var client = new Client(command);
                    clients.add(client);
                    // Run the reader synchronously. The real bridge writer runs on its own thread.
                    new BridgeSession(client, http, info, null, scope, BridgeSession.Companion.liveCapacityFor(http),
                            BridgeSession.DEFAULT_REPLY_CAPACITY).run();
                }
                if (command.equals("logs.tail")) {
                    report(command, logs, clients);
                } else {
                    report(command, events, clients);
                    events.add(new AnalyticsEvent(0, 1, "app", "view", Map.of(), Map.of(), false, 96));
                    report("after-event", events, clients);
                }
            }
        } finally {
            CoroutineScopeKt.cancel(scope, null);
            http.close();
        }
    }
}
