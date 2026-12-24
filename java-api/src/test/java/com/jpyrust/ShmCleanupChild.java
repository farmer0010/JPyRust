package com.jpyrust;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

public final class ShmCleanupChild {

    private ShmCleanupChild() {
    }

    public static void main(String[] args) throws Exception {
        JPyRustBridge bridge = new JPyRustBridge("shm_cleanup_child")
                .requirements(Path.of(args[2]))
                .moduleDir(Path.of(args[1]));
        bridge.initialize(args[0]);
        bridge.call("ECHO", "x".getBytes(StandardCharsets.UTF_8), "");
        System.out.println("READY");
        System.out.flush();
        Thread.sleep(Long.MAX_VALUE);
    }
}
