package com.jpyrust.internal;

import java.io.*;
import java.nio.file.*;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

public class NativeLoader {

    private static final System.Logger LOGGER = System.getLogger("com.jpyrust");

    public static void load(String libName) {
        try {
            String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
            String extension;
            String osDir;
            if (os.contains("win")) {
                extension = ".dll";
                osDir = "windows";
            } else if (os.contains("mac")) {
                extension = ".dylib";
                osDir = "darwin";
            } else {
                extension = ".so";
                osDir = "linux";
            }

            String filename = libName + extension;
            String platformDir = platformDir(osDir);

            String[] resourcePaths = {
                    "/natives/" + platformDir + "/" + filename,
                    "natives/" + platformDir + "/" + filename,
                    "/BOOT-INF/classes/natives/" + platformDir + "/" + filename,
                    filename
            };

            InputStream is = null;
            String foundPath = null;

            for (String path : resourcePaths) {
                LOGGER.log(System.Logger.Level.DEBUG, "Checking native path: " + path);
                is = NativeLoader.class.getResourceAsStream(path);
                if (is != null) {
                    foundPath = path;
                    LOGGER.log(System.Logger.Level.DEBUG, "Found native with class loader at: " + path);
                    break;
                }
            }

            if (is == null) {
                ClassLoader contextCL = Thread.currentThread().getContextClassLoader();
                if (contextCL != null) {
                    for (String path : resourcePaths) {
                        String adjustedPath = path.startsWith("/") ? path.substring(1) : path;
                        LOGGER.log(System.Logger.Level.DEBUG, "Checking context class loader path: " + adjustedPath);
                        is = contextCL.getResourceAsStream(adjustedPath);
                        if (is != null) {
                            foundPath = adjustedPath;
                            LOGGER.log(System.Logger.Level.DEBUG, "Found native with context class loader at: " + adjustedPath);
                            break;
                        }
                    }
                }
            }

            if (is == null) {
                throw new FileNotFoundException(notFoundMessage(platformDir, filename, resourcePaths));
            }

            Path tempPath = Files.createTempFile("jpyrust_" + libName + "_", extension);
            tempPath.toFile().deleteOnExit();

            try {
                Files.copy(is, tempPath, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                is.close();
            }

            System.load(tempPath.toAbsolutePath().toString());
            LOGGER.log(System.Logger.Level.DEBUG, "Loaded native " + libName + " from " + tempPath.toAbsolutePath());

        } catch (Throwable e) {
            throw new RuntimeException("Failed to load native library " + libName + ": " + e.getMessage(), e);
        }
    }

    static final List<String> CENTRAL_PLATFORMS = List.of("darwin-aarch64", "darwin-x86_64", "linux-aarch64",
            "linux-aarch64-musl", "linux-x86_64", "linux-x86_64-musl", "windows-x86_64");

    static String notFoundMessage(String platformDir, String filename, String[] triedPaths) {
        String detected = "os.name=" + System.getProperty("os.name") + ", os.arch=" + System.getProperty("os.arch");
        if (!CENTRAL_PLATFORMS.contains(platformDir)) {
            return "JPyRust has no native library for " + platformDir + " (" + detected + "). Supported platforms: "
                    + String.join(", ", CENTRAL_PLATFORMS) + ". To run on this machine, build the native library from source"
                    + " (see docs/CONTRIBUTING.md).";
        }
        return "Native library " + filename + " for " + platformDir + " (" + detected + ") is not in this JAR."
                + " The JAR from Maven Central (io.github.farmer0010:jpyrust) includes it; JitPack and source builds"
                + " only include the libraries committed to the repository. Tried: " + String.join(", ", triedPaths);
    }

    // Alpine and other musl-based Linux distributions cannot load a glibc library, so they get their own build.
    static String platformDir(String osDir) {
        String dir = osDir + "-" + normalizeArch(System.getProperty("os.arch"));
        return osDir.equals("linux") && isMusl() ? dir + "-musl" : dir;
    }

    public static boolean isMusl() {
        try (DirectoryStream<Path> loaders = Files.newDirectoryStream(Paths.get("/lib"), "ld-musl-*.so.1")) {
            return loaders.iterator().hasNext();
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    public static String normalizeArch(String arch) {
        String a = arch.toLowerCase(Locale.ROOT);
        if (a.equals("amd64") || a.equals("x86_64") || a.equals("x64")) {
            return "x86_64";
        }
        if (a.equals("aarch64") || a.equals("arm64")) {
            return "aarch64";
        }
        return a;
    }

    public static Path extractZip(String resourcePath, String prefix) {
        try {
            Path targetDir = Files.createTempDirectory(prefix);
            targetDir.toFile().deleteOnExit();
            return extractZip(resourcePath, targetDir);
        } catch (IOException e) {
            throw new RuntimeException("Failed to create temp directory with prefix: " + prefix, e);
        }
    }

    public static void extractFile(String resourcePath, Path targetFile) {
        try {
            InputStream is = NativeLoader.class.getResourceAsStream(resourcePath);
            if (is == null) {
                throw new FileNotFoundException("Resource not found: " + resourcePath);
            }
            if (targetFile.getParent() != null) {
                Files.createDirectories(targetFile.getParent());
            }
            try (is) {
                Files.copy(is, targetFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed to extract resource: " + resourcePath, e);
        }
    }

    public static Path extractZip(String resourcePath, Path targetDir) {
        try (InputStream is = NativeLoader.class.getResourceAsStream(resourcePath)) {
            if (is == null) {
                throw new FileNotFoundException("Resource not found: " + resourcePath);
            }
            return unzip(is, targetDir);
        } catch (IOException e) {
            throw new RuntimeException("Failed to extract ZIP resource: " + resourcePath, e);
        }
    }

    private static Path unzip(InputStream is, Path targetDir) throws IOException {
        if (!Files.exists(targetDir)) {
            Files.createDirectories(targetDir);
        }

        try (ZipInputStream zis = new ZipInputStream(is)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                Path newPath = targetDir.resolve(entry.getName()).normalize();
                if (!newPath.startsWith(targetDir)) {
                    throw new IOException("Zip entry is outside of the target dir: " + entry.getName());
                }

                if (entry.isDirectory()) {
                    Files.createDirectories(newPath);
                } else {
                    if (newPath.getParent() != null) {
                        Files.createDirectories(newPath.getParent());
                    }
                    try (OutputStream os = Files.newOutputStream(newPath)) {
                        byte[] buffer = new byte[1024];
                        int len;
                        while ((len = zis.read(buffer)) > 0) {
                            os.write(buffer, 0, len);
                        }
                    }
                }
            }
        }
        return targetDir;
    }
}
