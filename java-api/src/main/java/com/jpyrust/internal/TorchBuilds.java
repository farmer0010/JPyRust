package com.jpyrust.internal;

import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TorchBuilds {

    public static final String DEFAULT = "default";
    public static final String AUTO = "auto";
    public static final String CPU = "cpu";
    public static final String INDEX = "https://download.pytorch.org/whl/";

    private static final List<String> CUDA_BUILDS = List.of("cu132", "cu130", "cu129", "cu128", "cu126", "cu124", "cu121", "cu118");
    private static final Pattern BUILD = Pattern.compile("default|auto|cpu|cu\\d{3}|rocm\\d+(\\.\\d+)*");
    private static final Pattern DRIVER_CUDA = Pattern.compile("CUDA Version:\\s*(\\d+)\\.(\\d+)");
    private static final Pattern TORCH_LINE = Pattern.compile("^\\s*(torch|torchvision|torchaudio)\\s*([=<>!~;\\[].*)?$");
    private static final Pattern TORCH_PIN = Pattern.compile("^\\s*torch\\s*==\\s*([0-9][^\\s;]*)");
    private static final Pattern PYTHON_MARKER =
            Pattern.compile(";\\s*python_version\\s*(<=|>=|==|!=|<|>)\\s*[\"'](\\d+)\\.(\\d+)[\"']\\s*$");

    private TorchBuilds() {
    }

    public static String validate(String build) {
        String normalized = build.trim().toLowerCase(Locale.ROOT);
        if (!BUILD.matcher(normalized).matches()) {
            throw new IllegalArgumentException("Unknown torch build: " + build
                    + " (use default, auto, cpu, a CUDA build such as cu121, or a ROCm build such as rocm6.2)");
        }
        return normalized;
    }

    public static List<String> torchRequirements(String requirements) {
        List<String> lines = new ArrayList<>();
        for (String line : requirements.split("\\R")) {
            String withoutComment = line.replaceFirst("#.*", "").trim();
            if (TORCH_LINE.matcher(withoutComment).matches()) {
                lines.add(withoutComment);
            }
        }
        return lines;
    }

    // Requirements may pin a different torch per Python version ("torch==2.2.0; python_version < \"3.13\""). Without
    // a known version (a custom interpreter) the first pin is used.
    public static Optional<String> pinnedTorch(List<String> torchLines, String pythonVersion) {
        for (String line : torchLines) {
            Matcher matcher = TORCH_PIN.matcher(line);
            if (matcher.find() && (pythonVersion == null || appliesTo(line, pythonVersion))) {
                return Optional.of(matcher.group(1));
            }
        }
        return Optional.empty();
    }

    private static boolean appliesTo(String line, String pythonVersion) {
        Matcher marker = PYTHON_MARKER.matcher(line);
        if (!marker.find()) {
            return true;
        }
        String[] parts = pythonVersion.replaceAll("t$", "").split("\\.");
        int actual = Integer.parseInt(parts[0]) * 100 + Integer.parseInt(parts[1]);
        int bound = Integer.parseInt(marker.group(2)) * 100 + Integer.parseInt(marker.group(3));
        return switch (marker.group(1)) {
            case "<" -> actual < bound;
            case "<=" -> actual <= bound;
            case ">" -> actual > bound;
            case ">=" -> actual >= bound;
            case "==" -> actual == bound;
            default -> actual != bound;
        };
    }

    static Optional<String> driverCuda(String nvidiaSmiOutput) {
        Matcher matcher = DRIVER_CUDA.matcher(nvidiaSmiOutput);
        return matcher.find() ? Optional.of(matcher.group(1) + "." + matcher.group(2)) : Optional.empty();
    }

    public static String recommend(boolean mac, Optional<String> driverCuda, Optional<String> pinnedTorch,
            BiPredicate<String, String> published) {
        if (mac) {
            return DEFAULT;
        }
        if (driverCuda.isEmpty()) {
            return CPU;
        }
        int driver = cudaNumber(driverCuda.get());
        for (String build : CUDA_BUILDS) {
            if (Integer.parseInt(build.substring(2)) <= driver
                    && (pinnedTorch.isEmpty() || published.test(build, pinnedTorch.get()))) {
                return build;
            }
        }
        return CPU;
    }

    public static Optional<String> detectDriverCuda() {
        try {
            Process process = new ProcessBuilder("nvidia-smi").redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes());
            if (!process.waitFor(20, TimeUnit.SECONDS) || process.exitValue() != 0) {
                process.destroyForcibly();
                return Optional.empty();
            }
            return driverCuda(output);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public static int detectGpuCount() {
        try {
            Process process = new ProcessBuilder("nvidia-smi", "-L").redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes());
            if (!process.waitFor(20, TimeUnit.SECONDS) || process.exitValue() != 0) {
                process.destroyForcibly();
                return 0;
            }
            return gpuCount(output);
        } catch (Exception e) {
            return 0;
        }
    }

    public static Optional<String> detectAppleChip() {
        try {
            Process process = new ProcessBuilder("sysctl", "-n", "machdep.cpu.brand_string").start();
            String output = new String(process.getInputStream().readAllBytes()).trim();
            if (!process.waitFor(20, TimeUnit.SECONDS) || process.exitValue() != 0) {
                process.destroyForcibly();
                return Optional.empty();
            }
            return output.startsWith("Apple") ? Optional.of(output) : Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    static int gpuCount(String nvidiaSmiList) {
        return (int) nvidiaSmiList.lines().filter(line -> line.startsWith("GPU ")).count();
    }

    public static boolean published(String build, String torchVersion) {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .proxy(ProxySelector.getDefault())
                    .connectTimeout(Duration.ofSeconds(20))
                    .build();
            HttpResponse<String> page = client.send(
                    HttpRequest.newBuilder(URI.create(INDEX + build + "/torch/")).timeout(Duration.ofSeconds(60)).build(),
                    HttpResponse.BodyHandlers.ofString());
            return page.statusCode() == 200 && (page.body().contains("torch-" + torchVersion + "+" + build + "-")
                    || page.body().contains("torch-" + torchVersion + "%2B" + build + "-"));
        } catch (Exception e) {
            return false;
        }
    }

    private static int cudaNumber(String version) {
        String[] parts = version.split("\\.");
        return Integer.parseInt(parts[0]) * 10 + Integer.parseInt(parts[1]);
    }
}
