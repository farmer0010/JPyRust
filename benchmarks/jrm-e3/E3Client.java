import com.jpyrust.JPyRustBridge;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;

public class E3Client {
    static final int N = 1 << 20;

    public static void main(String[] args) {
        String label = args.length > 0 ? args[0] : "";
        String token = System.getenv("JPYRUST_REMOTE_TOKEN");
        Random r = new Random(42);
        ByteBuffer floats = ByteBuffer.allocate(N).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < N / 4; i++) {
            floats.putFloat((float) r.nextGaussian());
        }
        byte[] image = new byte[N];
        for (int i = 0; i < N; i++) {
            image[i] = (byte) Math.min(255, Math.max(0, (i % 1024 + i / 1024) / 8 + r.nextInt(9) - 4));
        }
        StringBuilder json = new StringBuilder();
        while (json.length() < N) {
            json.append("{\"id\":").append(r.nextInt(100000)).append(",\"label\":\"person\",\"score\":")
                .append(String.format("%.4f", r.nextDouble())).append(",\"box\":[")
                .append(r.nextInt(640)).append(',').append(r.nextInt(480)).append(',')
                .append(r.nextInt(640)).append(',').append(r.nextInt(480)).append("]},");
        }
        byte[][] payloads = {floats.array(), image, json.substring(0, N).getBytes(StandardCharsets.UTF_8)};
        String[] names = {"float32", "uint8-image", "json"};
        try (JPyRustBridge plain = new JPyRustBridge("detector").remote("127.0.0.1:7075", token);
                JPyRustBridge packed = new JPyRustBridge("detector").remote("127.0.0.1:7075", token).remoteCompression(true)) {
            plain.initialize();
            packed.initialize();
            for (int p = 0; p < payloads.length; p++) {
                double off = median(plain, payloads[p]);
                double on = median(packed, payloads[p]);
                System.out.printf("%s %-12s off %7.1f ms  remoteCompression %7.1f ms  (%.2fx)%n", label, names[p], off, on, off / on);
            }
        }
    }

    static double median(JPyRustBridge bridge, byte[] input) {
        double[] samples = new double[10];
        for (int i = 0; i < 12; i++) {
            long t0 = System.nanoTime();
            byte[] out = bridge.call("ECHO", input, "");
            long t = System.nanoTime() - t0;
            if (!Arrays.equals(out, input)) {
                throw new AssertionError("echo mismatch");
            }
            if (i >= 2) {
                samples[i - 2] = t / 1e6;
            }
        }
        Arrays.sort(samples);
        return samples[5];
    }
}
