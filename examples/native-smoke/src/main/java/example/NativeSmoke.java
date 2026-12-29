package example;

import com.jpyrust.ArrayRef;
import com.jpyrust.GpuOutOfMemoryException;
import com.jpyrust.JPyRustBridge;
import com.jpyrust.NDArray;
import com.jpyrust.RemoteAgent;
import com.jpyrust.TaskFailedException;
import com.jpyrust.WorkerCrashedException;
import com.jpyrust.WorkerTimeoutException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;

public class NativeSmoke {

    public static void main(String[] args) throws Exception {
        JPyRustBridge python = new JPyRustBridge("native-smoke")
                .requirements(Path.of("python/requirements.txt"))
                .moduleDir(Path.of("python/tasks"))
                .timeouts(Duration.ofMinutes(10), Duration.ofSeconds(3));
        try {
            python.initialize();

            check("CALL", "hello".equals(python.call("ECHO", "hello")), "ECHO returned the input");

            String line = "[native-smoke] [python] written to stderr";
            check("LOG", loggedWithin(Duration.ofSeconds(10), line, () -> python.call("STDERR", "written to stderr")),
                    "worker stderr reached the com.jpyrust logger");

            try (ArrayRef input = python.put(NDArray.of(new float[] {1, 2, 3}, 3));
                 ArrayRef doubled = python.callRef("DOUBLE", input, "")) {
                float[] values = doubled.fetch().toFloatArray();
                check("ARRAYREF", Arrays.equals(values, new float[] {2, 4, 6}), "doubled " + Arrays.toString(values) + " in shared memory");
            }

            String token = "native-smoke-token-0123456789";
            try (RemoteAgent agent = RemoteAgent.start(python, new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), token);
                 JPyRustBridge remote = new JPyRustBridge("native-smoke-remote")
                         .remote("127.0.0.1:" + agent.address().getPort(), token)) {
                remote.initialize();
                List<String> counted;
                try (Stream<String> stream = remote.callStream("COUNT", "3")) {
                    counted = stream.toList();
                }
                float[] doubled;
                try (ArrayRef input = remote.put(NDArray.of(new float[] {1, 2}, 2));
                     ArrayRef output = remote.callRef("DOUBLE", input, "")) {
                    doubled = output.fetch().toFloatArray();
                }
                check("REMOTE", "over tcp".equals(remote.call("ECHO", "over tcp")) && counted.equals(List.of("0", "1", "2"))
                        && Arrays.equals(doubled, new float[] {2, 4}), "call, stream " + counted + " and ref " + Arrays.toString(doubled)
                        + " through an agent on port " + agent.address().getPort());
            }

            try (Stream<String> stream = python.callStream("COUNT", "5")) {
                List<String> values = stream.toList();
                check("STREAM", values.equals(List.of("0", "1", "2", "3", "4")), "read " + values);
            }

            try (Stream<String> stream = python.callStream("COUNT", "1000")) {
                Iterator<String> it = stream.iterator();
                check("CANCEL", "0".equals(it.next()) && "1".equals(it.next()), "closed after two of 1000 values");
            }
            check("REUSE", "after cancel".equals(python.call("ECHO", "after cancel")), "worker free after the cancelled stream");

            String message = expect(TaskFailedException.class, () -> python.call("FAIL", ""));
            check("FAIL", message.contains("ValueError: bad input"), message);

            String before = python.call("PID", "");
            message = expect(WorkerTimeoutException.class, () -> python.call("SLEEP", "30"));
            check("TIMEOUT", !before.equals(python.call("PID", "")), message + "; worker restarted");

            message = expect(WorkerCrashedException.class, () -> python.call("CRASH", ""));
            check("CRASH", "after crash".equals(python.call("ECHO", "after crash")), message + "; worker restarted");

            message = expect(GpuOutOfMemoryException.class, () -> python.call("GPU_OOM", ""));
            check("GPU_OOM", message.contains("CUDA out of memory"), message);
        } finally {
            python.close();
        }
        System.out.println("CLOSE    ok");
    }

    private static boolean loggedWithin(Duration wait, String message, Runnable action) throws InterruptedException {
        List<String> messages = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                messages.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger logger = Logger.getLogger("com.jpyrust");
        logger.addHandler(handler);
        try {
            action.run();
            long deadline = System.nanoTime() + wait.toNanos();
            while (!messages.contains(message) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            return messages.contains(message);
        } finally {
            logger.removeHandler(handler);
        }
    }

    private static void check(String step, boolean ok, String detail) {
        System.out.printf("%-8s %s%n", step, detail);
        if (!ok) {
            throw new IllegalStateException(step + " failed: " + detail);
        }
    }

    private static String expect(Class<? extends RuntimeException> type, Runnable call) {
        try {
            call.run();
        } catch (RuntimeException e) {
            if (e.getClass() == type) {
                return e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            throw new IllegalStateException("expected " + type.getSimpleName() + " but got " + e, e);
        }
        throw new IllegalStateException("expected " + type.getSimpleName() + " but the call succeeded");
    }
}
