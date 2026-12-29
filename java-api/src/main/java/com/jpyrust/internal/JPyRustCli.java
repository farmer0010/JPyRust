package com.jpyrust.internal;

import com.jpyrust.JPyRustBridge;
import com.jpyrust.JPyRustException;
import com.jpyrust.RemoteAgent;

import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

public final class JPyRustCli {

    private static final String USAGE = String.join("\n",
            "Usage: java -jar jpyrust.jar <command> [options]",
            "",
            "Commands:",
            "  doctor                 Show this machine's OS, GPU and the recommended settings",
            "  setup [options]        Download Python and install the environment ahead of time",
            "  agent [options]        Serve workers to JPyRustBridge.remote(...) clients (experimental)",
            "  version                Print the JPyRust version",
            "",
            "Options for setup:",
            "  --instance <id>        Instance id (default: default)",
            "  --work-dir <dir>       Instance directory (default: ~/.jpyrust/<id>)",
            "  --python-version <v>   3.11, 3.12, 3.13, 3.14 or 3.14t",
            "  --python <path>        Build the venv from this interpreter instead",
            "  --torch <build>        default, auto, cpu, cu118, cu121, ...",
            "  --extras <a,b>         vision, audio, ml, llm, embedding",
            "  --requirements <file>  pip requirements",
            "  --module-dir <dir>     Task modules to import (repeatable)",
            "",
            "Options for agent (plus every option of setup):",
            "  --port <n>             Port to listen on (default: 7070)",
            "  --bind <address>       Address to listen on (default: 127.0.0.1; reach it through an SSH tunnel)",
            "  --workers <n>          Python worker processes (default: 1)",
            "  The token comes from JPYRUST_AGENT_TOKEN; without it the agent makes one and prints it.",
            "",
            "Every option can also be set when the application runs, without code changes:",
            "  -Djpyrust.python-version=3.12  -Djpyrust.torch=auto  -Djpyrust.devices=cuda:0,cuda:1  -Djpyrust.workers=4",
            "  or JPYRUST_PYTHON_VERSION, JPYRUST_TORCH, JPYRUST_DEVICES, JPYRUST_WORKERS");

    private JPyRustCli() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 0 || args[0].equals("--help") || args[0].equals("-h") || args[0].equals("help")) {
            out.println(USAGE);
            return args.length == 0 ? 1 : 0;
        }
        try {
            return switch (args[0]) {
                case "doctor" -> doctor(out);
                case "setup" -> setup(Arrays.copyOfRange(args, 1, args.length), out);
                case "agent" -> agent(Arrays.copyOfRange(args, 1, args.length), out, err);
                case "version" -> {
                    out.println(version());
                    yield 0;
                }
                default -> {
                    err.println("Unknown command: " + args[0]);
                    err.println(USAGE);
                    yield 1;
                }
            };
        } catch (IllegalArgumentException | IllegalStateException e) {
            err.println(e.getMessage());
            return 1;
        } catch (JPyRustException e) {
            err.println(e.getMessage() + (e.getCause() != null ? ": " + e.getCause().getMessage() : ""));
            return 2;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 130;
        }
    }

    private static int doctor(PrintStream out) {
        String os = System.getProperty("os.name", "");
        boolean mac = os.toLowerCase(Locale.ROOT).contains("mac");
        String arch = NativeLoader.normalizeArch(System.getProperty("os.arch"));
        Optional<String> cuda = TorchBuilds.detectDriverCuda();
        int gpus = cuda.isPresent() ? TorchBuilds.detectGpuCount() : 0;
        String torch = TorchBuilds.recommend(mac, cuda, Optional.of("2.14.1"), TorchBuilds::published);

        out.println("JPyRust " + version());
        out.printf("  OS        %s %s%n", os, arch);
        out.printf("  Java      %s%n", System.getProperty("java.version"));
        out.printf("  GPU       %s%n", cuda.map(v -> gpus + " NVIDIA GPU(s), driver supports CUDA " + v)
                .orElse(mac ? TorchBuilds.detectAppleChip().orElse("Apple") + " GPU through MPS (torch picks it up automatically)"
                        : "no NVIDIA GPU found (nvidia-smi)"));
        out.printf("  Cache     %s%n", cachedPythons());
        out.println();
        out.println("Recommended");
        out.printf("  python-version  3.12 (3.11, 3.13 and 3.14 also work; the built-in extras use torch 2.14 on all of them)%n");
        out.printf("  torch           %s%s%n", torch, torch.equals(TorchBuilds.CPU) && !mac
                ? " (no GPU: the CPU build skips gigabytes of CUDA libraries)" : "");
        if (gpus > 1) {
            out.printf("  devices         %s (one worker per GPU)%n",
                    IntStream.range(0, gpus).mapToObj(i -> "cuda:" + i).collect(Collectors.joining(",")));
        }
        out.println();
        out.println("Apply without code changes:");
        out.printf("  java -Djpyrust.torch=%s%s -jar app.jar%n", torch,
                gpus > 1 ? " -Djpyrust.devices=" + IntStream.range(0, gpus).mapToObj(i -> "cuda:" + i)
                        .collect(Collectors.joining(",")) : "");
        out.println("Prepare an environment ahead of time (for example in a Docker build):");
        out.printf("  java -jar jpyrust.jar setup --instance <id> --torch %s --extras vision%n", torch);
        return 0;
    }

    private record Configured(JPyRustBridge bridge, String instance, String directory) {
    }

    private static int setup(String[] args, PrintStream out) {
        Configured configured = configure(args);
        JPyRustBridge bridge = configured.bridge();
        long started = System.nanoTime();
        try (bridge) {
            bridge.initialize(configured.directory());
            out.printf("Ready in %.1f s%n", (System.nanoTime() - started) / 1e9);
            out.println("  instance  " + configured.instance());
            out.println("  directory " + configured.directory());
            out.println("  torch     " + bridge.torchBuild());
            out.println("  worker    " + bridge.statusIfIdle().orElse("all workers busy"));
        }
        return 0;
    }

    private static int agent(String[] args, PrintStream out, PrintStream err) throws InterruptedException {
        String bind = "127.0.0.1";
        int port = 7070;
        int workers = 1;
        List<String> rest = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String option = args[i];
            if (!option.equals("--bind") && !option.equals("--port") && !option.equals("--workers")) {
                rest.add(option);
                continue;
            }
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("Missing value for " + option);
            }
            String value = args[++i];
            switch (option) {
                case "--bind" -> bind = value;
                case "--port" -> port = Integer.parseInt(value);
                default -> workers = Integer.parseInt(value);
            }
        }
        Configured configured = configure(rest.toArray(String[]::new));
        JPyRustBridge bridge = configured.bridge().workers(workers);
        String token = System.getenv("JPYRUST_AGENT_TOKEN");
        boolean generated = token == null || token.isEmpty();
        if (generated) {
            byte[] random = new byte[24];
            new SecureRandom().nextBytes(random);
            token = HexFormat.of().formatHex(random);
        }
        bridge.initialize(configured.directory());
        RemoteAgent agent;
        try {
            InetSocketAddress address = new InetSocketAddress(bind, port);
            agent = RemoteAgent.start(bridge, address, token);
            if (!InetAddress.getByName(bind).isLoopbackAddress()) {
                err.println("Warning: the agent listens on " + bind + " without encryption; anyone who can reach it and"
                        + " has the token can run tasks. Prefer 127.0.0.1 with an SSH tunnel.");
            }
        } catch (IOException e) {
            bridge.close();
            throw new JPyRustException("Could not listen on " + bind + ":" + port, e);
        }
        out.println("Agent listening on " + agent.address() + " with " + workers + " worker(s)");
        if (generated) {
            out.println("  token   " + token);
        }
        int listening = agent.address().getPort();
        out.println("  connect ssh -N -L " + listening + ":127.0.0.1:" + listening + " <user>@<this server>");
        out.println("          new JPyRustBridge(\"" + configured.instance() + "\").remote(\"127.0.0.1:" + listening
                + "\", token)");
        CountDownLatch stopped = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                agent.close();
            } catch (IOException ignored) {
            }
            bridge.close();
            stopped.countDown();
        }));
        stopped.await();
        return 0;
    }

    private static Configured configure(String[] args) {
        String instance = "default";
        String workDir = null;
        List<String> extras = new ArrayList<>();
        List<Path> moduleDirs = new ArrayList<>();
        String pythonVersion = null;
        String torch = null;
        Path python = null;
        Path requirements = null;
        for (int i = 0; i < args.length; i++) {
            String option = args[i];
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("Missing value for " + option);
            }
            String value = args[++i];
            switch (option) {
                case "--instance" -> instance = value;
                case "--work-dir" -> workDir = value;
                case "--python-version" -> pythonVersion = value;
                case "--python" -> python = Path.of(value);
                case "--torch" -> torch = value;
                case "--extras" -> extras.addAll(Arrays.stream(value.split(",")).map(String::trim)
                        .filter(name -> !name.isEmpty()).toList());
                case "--requirements" -> requirements = Path.of(value);
                case "--module-dir" -> moduleDirs.add(Path.of(value));
                default -> throw new IllegalArgumentException("Unknown option: " + option + "\n\n" + USAGE);
            }
        }

        JPyRustBridge bridge = new JPyRustBridge(instance).extras(extras.toArray(String[]::new));
        if (pythonVersion != null) {
            bridge.pythonVersion(pythonVersion);
        }
        if (torch != null) {
            bridge.torch(torch);
        }
        if (python != null) {
            bridge.python(python);
        }
        if (requirements != null) {
            bridge.requirements(requirements);
        }
        moduleDirs.forEach(bridge::moduleDir);
        String directory = workDir != null ? workDir
                : Path.of(System.getProperty("user.home"), ".jpyrust", instance).toString();
        return new Configured(bridge, instance, directory);
    }

    private static String cachedPythons() {
        Path cache = Path.of(System.getProperty("user.home"), ".jpyrust", "cache");
        try (var entries = Files.list(cache)) {
            String names = entries.map(path -> path.getFileName().toString())
                    .filter(name -> name.startsWith("cpython-") && !name.endsWith(".tar.gz"))
                    .map(name -> name.substring("cpython-".length(), name.indexOf('+')))
                    .sorted()
                    .collect(Collectors.joining(", "));
            return names.isEmpty() ? "no Python downloaded yet" : "Python " + names + " in " + cache;
        } catch (Exception e) {
            return "no Python downloaded yet";
        }
    }

    private static String version() {
        String version = JPyRustCli.class.getPackage().getImplementationVersion();
        return version != null ? version : "development build";
    }
}
