package com.jpyrust;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

/**
 * Runs blocking native calls off virtual threads. A virtual thread that blocks inside a JNI frame keeps its carrier
 * thread for the whole Python task (still true after JEP 491), so a few slow calls can stall every other virtual
 * thread. On a virtual thread the call runs on a platform thread instead, and the virtual thread waits on a Future,
 * which releases its carrier.
 */
final class PlatformThreads {

    private static final MethodHandle IS_VIRTUAL = isVirtualHandle();

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "jpyrust-native");
        thread.setDaemon(true);
        return thread;
    });

    private PlatformThreads() {
    }

    static <T> T call(Supplier<T> action) {
        if (!isVirtual(Thread.currentThread())) {
            return action.get();
        }
        Future<T> future = EXECUTOR.submit(action::get);
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return future.get();
                } catch (InterruptedException e) {
                    // The native call cannot be abandoned: the worker it holds goes back to the pool only after it
                    // returns. Wait it out like a platform thread would, then restore the interrupt.
                    interrupted = true;
                }
            }
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new JPyRustException("Native call failed", cause);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    static boolean isVirtual(Thread thread) {
        if (IS_VIRTUAL == null) {
            return false;
        }
        try {
            return (boolean) IS_VIRTUAL.invokeExact(thread);
        } catch (Throwable e) {
            return false;
        }
    }

    private static MethodHandle isVirtualHandle() {
        try {
            return MethodHandles.publicLookup().findVirtual(Thread.class, "isVirtual", MethodType.methodType(boolean.class));
        } catch (ReflectiveOperationException e) {
            return null; // Java 17-20: no virtual threads
        }
    }
}
