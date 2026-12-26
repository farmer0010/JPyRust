import com.jpyrust.ArrayRef;
import com.jpyrust.JPyRustBridge;
import com.jpyrust.NDArray;
import java.util.Arrays;

public class E2Client {
    public static void main(String[] args) {
        String label = args.length > 0 ? args[0] : "";
        try (JPyRustBridge bridge = new JPyRustBridge("detector").remote("127.0.0.1:7075", System.getenv("JPYRUST_REMOTE_TOKEN"))) {
            bridge.initialize();
            for (int size : new int[] {16, 65_536, 1 << 20}) {
                byte[] input = new byte[size];
                Arrays.fill(input, (byte) 3);
                int n = size > 100_000 ? 200 : 1000;
                long[] samples = new long[n];
                for (int i = 0; i < 100 + n; i++) {
                    long t0 = System.nanoTime();
                    byte[] out = bridge.call("ECHO", input, "");
                    long t = System.nanoTime() - t0;
                    if (!Arrays.equals(out, input)) {
                        throw new AssertionError("echo mismatch");
                    }
                    if (i >= 100) {
                        samples[i - 100] = t;
                    }
                }
                Arrays.sort(samples);
                System.out.printf("%s ECHO %8d B  p50 %8.1f us  p99 %8.1f us%n", label, size, samples[n / 2] / 1e3, samples[n * 99 / 100] / 1e3);
            }
            float[] values = new float[1 << 20];
            for (int i = 0; i < values.length; i++) {
                values[i] = i % 7;
            }
            NDArray start = NDArray.of(values, values.length);
            for (int round = 0; round < 3; round++) {
                long t0 = System.nanoTime();
                NDArray current = start;
                for (int step = 0; step < 5; step++) {
                    current = bridge.call("DOUBLE", current, "");
                }
                long bytesMs = (System.nanoTime() - t0) / 1_000_000;
                float bytesLast = current.toFloatArray()[values.length - 1];

                t0 = System.nanoTime();
                float refLast;
                ArrayRef ref = bridge.put(start);
                try {
                    for (int step = 0; step < 5; step++) {
                        ArrayRef next = bridge.callRef("DOUBLE", ref, "");
                        ref.close();
                        ref = next;
                    }
                    refLast = ref.fetch().toFloatArray()[values.length - 1];
                } finally {
                    ref.close();
                }
                long refMs = (System.nanoTime() - t0) / 1_000_000;
                if (bytesLast != refLast) {
                    throw new AssertionError("chain mismatch " + bytesLast + " vs " + refLast);
                }
                System.out.printf("%s CHAIN 4 MB x5 DOUBLE  bytes each call %5d ms   put/callRef/fetch %5d ms   last=%.0f%n",
                        label, bytesMs, refMs, refLast);
            }
        }
    }
}
