package com.jpyrust;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.stream.Stream;

/** @deprecated Use {@link TaskCalls#proxy(Class, TaskCalls)}; moves to {@code com.jpyrust.internal} in 3.0.0. */
@Deprecated(since = "2.5.0", forRemoval = true)
public final class TaskProxy {

    public interface Calls extends TaskCalls {
        byte[] call(String task, byte[] input, String args);

        CompletableFuture<byte[]> callAsync(String task, byte[] input, String args);

        Stream<byte[]> callStream(String task, byte[] input, String args);
    }

    private enum Mode { CALL, ASYNC, STREAM }

    private static final Set<Class<?>> INPUTS = Set.of(byte[].class, String.class, NDArray.class);
    private static final Set<Class<?>> STREAM_ELEMENTS = Set.of(byte[].class, String.class);

    private record Binding(String task, Mode mode, boolean hasInput, boolean hasArgs, Function<byte[], Object> result) {
    }

    private TaskProxy() {
    }

    public static <T> T create(Class<T> type, Calls calls) {
        return build(type, calls);
    }

    static <T> T build(Class<T> type, TaskCalls calls) {
        if (!type.isInterface()) {
            throw new IllegalArgumentException(type.getName() + " is not an interface");
        }
        Map<Method, Binding> bindings = new HashMap<>();
        for (Method method : type.getMethods()) {
            if (!method.isDefault() && !Modifier.isStatic(method.getModifiers())) {
                bindings.put(method, bind(method));
            }
        }
        InvocationHandler handler = (proxy, method, args) -> {
            Binding binding = bindings.get(method);
            if (binding != null) {
                return invoke(binding, calls, args);
            }
            if (method.isDefault()) {
                return InvocationHandler.invokeDefault(proxy, method, args);
            }
            return switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> "JPyRust proxy for " + type.getName();
                default -> throw new UnsupportedOperationException(method.toString());
            };
        };
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    private static Object invoke(Binding binding, TaskCalls calls, Object[] args) {
        byte[] input = binding.hasInput ? toBytes(args[0]) : new byte[0];
        String taskArgs = binding.hasArgs ? (String) args[1] : "";
        return switch (binding.mode) {
            case CALL -> binding.result.apply(calls.call(binding.task, input, taskArgs));
            case ASYNC -> calls.callAsync(binding.task, input, taskArgs).thenApply(binding.result);
            case STREAM -> calls.callStream(binding.task, input, taskArgs).map(binding.result);
        };
    }

    private static Binding bind(Method method) {
        String name = method.getDeclaringClass().getSimpleName() + "." + method.getName();
        Class<?>[] params = method.getParameterTypes();
        if (params.length > 2 || (params.length >= 1 && !INPUTS.contains(params[0]))
                || (params.length == 2 && params[1] != String.class)) {
            throw new IllegalArgumentException(name + ": parameters must be (), (input) or (input, String args), "
                    + "with input a byte[], String or NDArray");
        }
        Task annotation = method.getAnnotation(Task.class);
        String task = annotation != null ? annotation.value() : method.getName().toUpperCase(Locale.ROOT);
        Type returned = method.getGenericReturnType();
        Mode mode = Mode.CALL;
        Class<?> result = method.getReturnType();
        if (result == CompletableFuture.class || result == Stream.class) {
            mode = result == Stream.class ? Mode.STREAM : Mode.ASYNC;
            if (!(returned instanceof ParameterizedType parameterized)
                    || !(parameterized.getActualTypeArguments()[0] instanceof Class<?> element)) {
                throw new IllegalArgumentException(name + ": give " + result.getSimpleName() + " an element type");
            }
            result = element;
            if (mode == Mode.STREAM && !STREAM_ELEMENTS.contains(result)) {
                throw new IllegalArgumentException(name + ": streams carry byte[] or String");
            }
        }
        return new Binding(task, mode, params.length >= 1, params.length == 2, converter(name, task, result));
    }

    private static Function<byte[], Object> converter(String name, String task, Class<?> type) {
        if (type == byte[].class) {
            return bytes -> bytes;
        }
        if (type == String.class) {
            return bytes -> new String(bytes, StandardCharsets.UTF_8);
        }
        if (type == NDArray.class) {
            return bytes -> JPyRustBridge.toArray(task, bytes);
        }
        if (type == void.class || type == Void.class) {
            return bytes -> null;
        }
        if (type == int.class || type == Integer.class) {
            return bytes -> parse(task, bytes, "an int", Integer::valueOf);
        }
        if (type == long.class || type == Long.class) {
            return bytes -> parse(task, bytes, "a long", Long::valueOf);
        }
        if (type == double.class || type == Double.class) {
            return bytes -> parse(task, bytes, "a double", Double::valueOf);
        }
        if (type == boolean.class || type == Boolean.class) {
            return bytes -> parse(task, bytes, "a boolean", text -> switch (text.toLowerCase(Locale.ROOT)) {
                case "true" -> true;
                case "false" -> false;
                default -> throw new IllegalArgumentException(text);
            });
        }
        throw new IllegalArgumentException(name + ": unsupported return type " + type.getSimpleName()
                + " (use void, byte[], String, NDArray, int, long, double, boolean, or a CompletableFuture or Stream of them)");
    }

    private static Object parse(String task, byte[] bytes, String what, Function<String, Object> parser) {
        String text = new String(bytes, StandardCharsets.UTF_8).trim();
        try {
            return parser.apply(text);
        } catch (RuntimeException e) {
            throw new JPyRustException("Task " + task + " returned '" + text + "', not " + what);
        }
    }

    private static byte[] toBytes(Object input) {
        if (input instanceof byte[] bytes) {
            return bytes;
        }
        if (input instanceof NDArray array) {
            return array.npyBytes();
        }
        return ((String) input).getBytes(StandardCharsets.UTF_8);
    }
}
