import dev.koga.hopi.android.internal.AndroidCapture;
import dev.koga.hopi.android.internal.BoundedCapture;
import dev.koga.hopi.android.internal.OkHttpRecord;
import dev.koga.hopi.core.store.HopiStore;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.Okio;
import okio.Source;
import okio.Timeout;

/** In-memory reads with a fixed upper bound on the bytes returned per source read. */
public final class CaptureBench {
    private static final int DEFAULT = 256 * 1024;
    private static final int MEDIUM = 2 * 1024 * 1024;
    private static final int LARGE = 8 * 1024 * 1024;

    public static void main(String[] args) throws Exception {
        boolean direct = args[2].equals("direct");
        ResponseTrial response = direct ? null : new ResponseTrial();
        try {
            if (direct) {
                for (int i = 0; i < 10; i++) {
                    copy(DEFAULT, 1024, false, 10);
                    copy(DEFAULT, 1024, true, 10);
                }
            } else {
                for (int i = 0; i < 64; i++) response.read(DEFAULT, 1024, DEFAULT);
            }
            // Warm both paths. Stopping at the default cap leaves the first large cells
            // measuring JIT recompilation, even for the control that drains every read.
            for (int i = 0; i < 24; i++) {
                if (direct) {
                    copy(MEDIUM, 128, false, 1);
                    copy(MEDIUM, 128, true, 1);
                } else {
                    response.read(MEDIUM, 128, LARGE);
                }
            }
            String label = args[0] + "," + args[1] + ",";
            for (int bytes : new int[]{65536, DEFAULT, MEDIUM, LARGE}) {
                for (int chunk : new int[]{8192, 1024, 128}) {
                    if (direct) {
                        int passes = Math.max(1, 1048576 / bytes);
                        measure(label + "retained", bytes, chunk, bytes, () -> copy(bytes, chunk, true, passes));
                        measure(label + "drained", bytes, chunk, bytes, () -> copy(bytes, chunk, false, passes));
                    } else {
                        for (int cap : new int[]{0, DEFAULT, LARGE}) {
                            if (cap == LARGE && bytes <= DEFAULT) continue;
                            measure(label + "bytes", bytes, chunk, cap, () -> response.read(bytes, chunk, cap));
                        }
                    }
                }
            }
        } finally {
            if (response != null) response.store.close();
        }
    }

    interface Trial {
        long run() throws Exception;
    }

    private static void measure(String label, int size, int chunk, int cap, Trial trial) throws Exception {
        trial.run();
        long[] times = new long[7];
        for (int i = 0; i < times.length; i++) times[i] = trial.run();
        Arrays.sort(times);
        System.out.printf(Locale.ROOT, "%s,%d,%d,%d,%.4f,%.4f,%.4f%n",
                label, size, chunk, cap, times[3] / 1e6, times[0] / 1e6, times[6] / 1e6);
    }

    private static byte[] fragment(int size) {
        byte[] bytes = new byte[size];
        new Random(4901L).nextBytes(bytes);
        return bytes;
    }

    private static void verify(byte[] bytes, int total, byte[] fragment) {
        if (bytes.length != total) throw new AssertionError("wrong length");
        for (int i = 0; i < total; i += Math.max(1, total / 4000)) {
            if (bytes[i] != fragment[i % fragment.length]) throw new AssertionError("wrong byte at " + i);
        }
    }

    private static long copy(int total, int chunk, boolean retain, int passes) throws Exception {
        byte[] data = fragment(chunk);
        long elapsed = 0;
        for (int pass = 0; pass < passes; pass++) {
            BoundedCapture capture = new BoundedCapture(total, total);
            Buffer sink = new Buffer();
            long start = System.nanoTime();
            for (int pos = 0; pos < total; pos += chunk) {
                int n = Math.min(chunk, total - pos);
                sink.write(data, 0, n);
                capture.take(sink, sink.size() - n, n);
                if (!retain) sink.skip(n);
            }
            capture.freeze();
            elapsed += System.nanoTime() - start;
            if (capture.getTotal() != total || sink.size() != (retain ? total : 0)) throw new AssertionError();
            verify(capture.bytes(), total, data);
            sink.clear();
        }
        return elapsed / passes;
    }

    private static final class ResponseTrial {
        final OkHttpClient client = new OkHttpClient();
        final Request request = new Request.Builder().url("https://hopi.invalid/").build();
        final HopiStore store = new HopiStore();

        long read(int total, int chunk, int cap) throws Exception {
            byte[] data = fragment(chunk);
            Source fragments = new Source() {
                int remaining = total;

                public long read(Buffer sink, long count) {
                    if (remaining == 0) return -1;
                    int n = (int) Math.min(count, Math.min(chunk, remaining));
                    sink.write(data, 0, n);
                    remaining -= n;
                    return n;
                }

                public Timeout timeout() { return Timeout.NONE; }
                public void close() {}
            };
            ResponseBody body = ResponseBody.create(Okio.buffer(fragments), null, total);
            if (cap > 0) {
                var record = new OkHttpRecord(new AndroidCapture.Target(store, cap), request, client.newCall(request), null);
                record.started();
                body = record.responded(new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK").header("Content-Type", "application/json").body(body).build()).body();
            }
            long start = System.nanoTime();
            byte[] bytes = body.bytes();
            long elapsed = System.nanoTime() - start;
            verify(bytes, total, data);
            if (cap > 0) {
                if (!store.awaitApplied(3000)) throw new AssertionError("store timeout");
                var records = store.getTransactions().getValue();
                var kept = records.get(records.size() - 1).getResponseBody();
                int n = Math.min(cap, total);
                if (kept.getTotalBytes() != total || kept.getTruncated() != (total > cap)
                        || kept.getBytes().length != n || !Arrays.equals(kept.getBytes(), 0, n, bytes, 0, n)) {
                    throw new AssertionError("wrong capture");
                }
            }
            return elapsed;
        }
    }
}
