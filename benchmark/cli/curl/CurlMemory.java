import com.sun.management.ThreadMXBean;
import dev.koga.hopi.cli.CliEnvironment;
import dev.koga.hopi.cli.MainKt;
import dev.koga.hopi.connect.BridgeClient;
import dev.koga.hopi.connect.RuntimeShutdownHooks;
import dev.koga.hopi.connect.SystemProcessRunner;
import dev.koga.hopi.core.bridge.*;
import dev.koga.hopi.core.model.CapturedBody;
import dev.koga.hopi.core.model.HttpTransaction;
import dev.koga.hopi.core.store.HopiStore;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import kotlin.Pair;
import kotlin.Unit;

import static java.nio.charset.StandardCharsets.UTF_8;

class CurlMemory {
    static final ThreadMXBean MX = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    static final int WARMUP = 2, RUNS = 5;
    static final String JSON = "application/json";
    static final byte[] EXPECTED = """
        curl -X POST 'https://example.test/cart?token=<redacted>' -H 'Content-Type: application/json' -H 'Authorization: <redacted>' --data-raw '{"q":"tea","password":"<redacted>"}'
        """.getBytes(UTF_8);

    static CapturedBody body(byte[] bytes) {
        return new CapturedBody(bytes, (long) bytes.length, false, JSON, null, null);
    }

    static HttpTransaction fixture(long id, int size) {
        String start = "{\"token\":\"OMIT_ME\",\"items\":[";
        String row = "{\"id\":123,\"name\":\"widget\",\"qty\":8,\"price\":75},";
        String json = start + row.repeat((size - start.length() - 4) / row.length()) + "{}]}";
        var type = new Pair<>("Content-Type", JSON);
        return HttpTransaction.Companion.pending(id, 1, "POST", "https://example.test/cart?token=OMIT_ME",
                List.of(type, new Pair<>("Authorization", "Bearer OMIT_ME")),
                body("{\"q\":\"tea\",\"password\":\"OMIT_ME\"}".getBytes(UTF_8)), "ktor", null, null)
            .completed(200, List.of(type, new Pair<>("Set-Cookie", "OMIT_ME")),
                body((json + " ".repeat(size - json.length())).getBytes(UTF_8)), 9, "HTTP/1.1");
    }

    static void client(Path file) {
        var args = List.of("curl", "1", "--bridge-file", file.toString());
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        Path dir = file.getParent();
        var env = new CliEnvironment(out, err, SystemProcessRunner.INSTANCE, Map.of(), dir.toString(), false,
                path -> false, RuntimeShutdownHooks.INSTANCE, 15000, InputStream.nullInputStream(), dir, dir, dir, 1L);
        long[] allocated = new long[RUNS];
        for (int i = -WARMUP; i < RUNS; i++) {
            out.reset();
            long before = MX.getCurrentThreadAllocatedBytes();
            int exit = MainKt.runCli(args, env);
            long bytes = MX.getCurrentThreadAllocatedBytes() - before;
            if (exit != 0 || err.size() != 0 || !Arrays.equals(out.toByteArray(), EXPECTED))
                throw new AssertionError("curl failed or redacted stdout changed");
            if (i >= 0) allocated[i] = bytes;
        }
        Arrays.sort(allocated);
        System.out.println(allocated[RUNS / 2] + " " + out.size());
    }

    record Sample(int request, int reply, long writer) {}

    // Same AgentBridgeServer and sessions as JvmAgentBridge, with counters at the socket boundary.
    static class Meter implements BridgeListener {
        final ServerSocket server;
        final List<Sample> samples = new CopyOnWriteArrayList<>();

        Meter() throws IOException {
            server = new ServerSocket(0, 8, BridgeClient.Companion.getLOOPBACK());
        }

        public BridgeConnection accept() {
            try {
                var socket = server.accept();
                var in = socket.getInputStream();
                var out = socket.getOutputStream();
                return new BridgeConnection() {
                    int lines, request, reply;
                    boolean sentHello;

                    public int read(byte[] buf) {
                        try {
                            int n = in.read(buf);
                            for (int i = 0; i < n; i++) {
                                if (lines == 2) request++; // skip token and hello
                                if (buf[i] == '\n') lines++;
                            }
                            return n;
                        } catch (IOException e) { throw new UncheckedIOException(e); }
                    }

                    public void write(byte[] buf, int n) {
                        // BridgeSession writes at most one line per slice, with LF on its final slice.
                        if (sentHello) reply += n;
                        if (n > 0 && buf[n - 1] == '\n') {
                            if (sentHello) samples.add(new Sample(request, reply, MX.getCurrentThreadAllocatedBytes()));
                            sentHello = true;
                        }
                        try { out.write(buf, 0, n); }
                        catch (IOException e) { throw new UncheckedIOException(e); }
                    }

                    public void shutdown() { close(); }
                    public void close() { try { socket.close(); } catch (IOException ignored) {} }
                };
            } catch (IOException e) { throw new UncheckedIOException(e); }
        }

        public void close() { try { server.close(); } catch (IOException ignored) {} }
    }

    public static void main(String[] args) throws Exception {
        if (!MX.isThreadAllocatedMemoryEnabled()) throw new IllegalStateException("Enable JVM thread allocation counters");
        if (args.length == 1) {
            client(Path.of(args[0]));
            return;
        }
        Path file = Path.of(args[0], "bridge.json");
        String pair = args[1], classpath = args[2], heap = args[4];
        int kib = Integer.parseInt(args[3]);
        var store = new HopiStore();
        var meter = new Meter();
        var token = BridgeToken.Companion.generate();
        var server = new AgentBridgeServer(meter, store, new BridgeInfo("mem", "jvm", null),
                token, AgentBridgeServer.MAX_CLIENTS, () -> Unit.INSTANCE);
        try {
            var tx = fixture(store.nextId(), kib * 1024);
            if (!store.getRedactor().getEnabled() || !store.submit(tx) || !store.awaitApplied(2000)
                    || store.get(1).getResponseBody().getCapturedBytes() != kib * 1024)
                throw new AssertionError("full response missing");
            Files.writeString(file, AgentBridgeServerKt.bridgeFileJson(meter.server.getLocalPort(), token));
            server.start();
            System.out.printf("%s %d %s ", pair, kib, heap);
            var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-XX:ActiveProcessorCount=2", "-Xmx" + heap + "m", "-cp", classpath, "CurlMemory", file.toString()).start();
            if (!child.waitFor(60, TimeUnit.SECONDS)) {
                child.destroyForcibly();
                throw new AssertionError("CLI timed out");
            }
            if (!tx.equals(store.get(1))) throw new AssertionError("store changed");
            String error = new String(child.getErrorStream().readAllBytes(), UTF_8);
            if (child.exitValue() != 0 && pair.equals("base/base") && heap.equals("32")
                    && error.contains("java.lang.OutOfMemoryError: Java heap space")) {
                System.out.println("OOM");
                return;
            }
            if (child.exitValue() != 0 || !error.isEmpty()) throw new AssertionError("CLI failed: " + error);
            if (meter.samples.size() != WARMUP + RUNS) throw new AssertionError("unexpected reply count");
            Sample first = meter.samples.get(0);
            for (Sample s : meter.samples) {
                if (s.request != first.request || s.reply != first.reply ||
                        (s.reply < kib * 1024) != pair.equals("candidate/candidate"))
                    throw new AssertionError("unexpected wire size, check classpaths");
            }
            long writer = meter.samples.stream().skip(WARMUP).mapToLong(Sample::writer).sorted().toArray()[RUNS / 2];
            System.out.printf("%d %d %d ", first.request, first.reply, writer);
            child.getInputStream().transferTo(System.out);
        } finally {
            server.close();
            store.close();
            Files.deleteIfExists(file);
        }
    }
}
