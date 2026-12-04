package com.jpyrust;

import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeJNIAccess;
import org.graalvm.nativeimage.hosted.RuntimeProxyCreation;
import org.graalvm.nativeimage.hosted.RuntimeReflection;

final class NativeImageFeature implements Feature {

    private final Set<Class<?>> proxies = ConcurrentHashMap.newKeySet();

    NativeImageFeature() {
    }

    @Override
    public String getDescription() {
        return "Registers the JNI access of the JPyRust native bridge and the interfaces passed to proxy()";
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        Map<Class<?>, List<Member>> jni;
        try {
            jni = jniAccess();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("JPyRust: JNI registration failed", e);
        }
        jni.forEach((type, members) -> {
            RuntimeReflection.register(type);
            RuntimeJNIAccess.register(type);
            for (Member member : members) {
                if (member instanceof Field field) {
                    RuntimeJNIAccess.register(field);
                } else {
                    RuntimeJNIAccess.register((Executable) member);
                }
            }
        });
        access.registerSubtypeReachabilityHandler((duringAnalysis, type) -> registerProxy(type), Object.class);
    }

    static Map<Class<?>, List<Member>> jniAccess() throws ReflectiveOperationException {
        Map<Class<?>, List<Member>> access = new LinkedHashMap<>();
        add(access, JPyRustBridge.class.getDeclaredField("instanceId"));
        add(access, JPyRustBridge.class.getDeclaredField("nativePtr"));
        add(access, JPyRustBridge.class.getDeclaredMethod("log", String.class, String.class));
        for (Class<?> exception : List.of(JPyRustException.class, TaskFailedException.class,
                WorkerTimeoutException.class, WorkerCrashedException.class, GpuOutOfMemoryException.class,
                RuntimeException.class)) {
            add(access, exception.getDeclaredConstructor(String.class));
        }
        add(access, Boolean.class.getDeclaredMethod("getBoolean", String.class));
        add(access, CharSequence.class.getDeclaredMethod("charAt", int.class));
        add(access, CharSequence.class.getDeclaredMethod("length"));
        add(access, CharSequence.class.getDeclaredMethod("subSequence", int.class, int.class));
        add(access, Class.class.getDeclaredMethod("forName", String.class));
        add(access, Class.class.getDeclaredMethod("forName", String.class, boolean.class, ClassLoader.class));
        add(access, Class.class.getDeclaredMethod("getClassLoader"));
        add(access, Class.class.getDeclaredMethod("getName"));
        add(access, ClassLoader.class.getDeclaredMethod("getSystemClassLoader"));
        add(access, ClassLoader.class.getDeclaredMethod("loadClass", String.class));
        add(access, String.class.getDeclaredMethod("intern"));
        add(access, Thread.class.getDeclaredMethod("currentThread"));
        add(access, Thread.class.getDeclaredMethod("getContextClassLoader"));
        add(access, Thread.class.getDeclaredMethod("getId"));
        add(access, Thread.class.getDeclaredMethod("getName"));
        add(access, Thread.class.getDeclaredMethod("setContextClassLoader", ClassLoader.class));
        add(access, Thread.class.getDeclaredMethod("setName", String.class));
        add(access, Throwable.class.getDeclaredMethod("addSuppressed", Throwable.class));
        add(access, Throwable.class.getDeclaredMethod("getCause"));
        add(access, Throwable.class.getDeclaredMethod("getMessage"));
        add(access, Throwable.class.getDeclaredMethod("getStackTrace"));
        add(access, Throwable.class.getDeclaredMethod("getSuppressed"));
        return access;
    }

    private static void add(Map<Class<?>, List<Member>> access, Member member) {
        access.computeIfAbsent(member.getDeclaringClass(), type -> new ArrayList<>()).add(member);
    }

    private void registerProxy(Class<?> type) {
        if (!type.isInterface() || type.isAnnotation() || !hasTaskMethod(type) || !proxies.add(type)) {
            return;
        }
        RuntimeReflection.register(type);
        RuntimeReflection.registerAllMethods(type);
        RuntimeReflection.register(type.getMethods());
        RuntimeProxyCreation.register(type);
    }

    private static boolean hasTaskMethod(Class<?> type) {
        try {
            for (Method method : type.getMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) && method.isAnnotationPresent(Task.class)) {
                    return true;
                }
            }
        } catch (LinkageError e) {
            return false;
        }
        return false;
    }
}
