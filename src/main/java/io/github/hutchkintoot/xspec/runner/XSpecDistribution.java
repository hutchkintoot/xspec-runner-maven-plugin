package io.github.hutchkintoot.xspec.runner;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The unpacked XSpec end-user distribution ({@code io.xspec:xspec:<version>:zip:enduser-files}).
 * <p>
 * The zip has a single top-level folder ({@code xspec-<version>/}); it is stripped while unpacking, so that
 * {@link #home()} always contains {@code src/}, {@code lib/} and so on, whatever the version.
 */
public final class XSpecDistribution {

    private static final String MARKER = ".unpacked-from";

    private final Path home;

    private XSpecDistribution(Path home) {
        this.home = home;
    }

    public Path home() {
        return home;
    }

    /** XSpec's own stylesheets: compiled tests whose modules lie below this folder are not counted for coverage. */
    public Path srcDir() {
        return home.resolve("src");
    }

    public Path resolve(String relative) {
        return home.resolve(relative);
    }

    /**
     * Unpacks {@code zip} into {@code targetDir}, unless it has already been unpacked from the same file.
     */
    public static synchronized XSpecDistribution unpack(Path zip, Path targetDir) throws IOException {
        String stamp = zip.toAbsolutePath() + "|" + Files.size(zip) + "|" + Files.getLastModifiedTime(zip).toMillis();
        Path marker = targetDir.resolve(MARKER);
        if (Files.isRegularFile(marker)
                && Files.readString(marker, StandardCharsets.UTF_8).equals(stamp)
                && Files.isDirectory(targetDir.resolve("src"))) {
            return new XSpecDistribution(targetDir);
        }
        deleteRecursively(targetDir);
        Files.createDirectories(targetDir);
        Path root = targetDir.toAbsolutePath().normalize();
        try (ZipFile zipFile = new ZipFile(zip.toFile())) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                int firstSlash = name.indexOf('/');
                if (firstSlash < 0 || firstSlash == name.length() - 1) {
                    continue; // the top-level folder itself
                }
                Path out = root.resolve(name.substring(firstSlash + 1)).normalize();
                if (!out.startsWith(root)) {
                    throw new IOException("Zip entry outside the target folder: " + name);
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(out);
                } else {
                    Files.createDirectories(out.getParent());
                    try (InputStream in = zipFile.getInputStream(entry)) {
                        Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
        if (!Files.isRegularFile(targetDir.resolve("src/compiler/compile-xslt-tests.xsl"))) {
            throw new IOException(zip + " does not look like an XSpec end-user distribution");
        }
        Files.writeString(marker, stamp, StandardCharsets.UTF_8);
        return new XSpecDistribution(targetDir);
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (var paths = Files.walk(dir)) {
            for (Path p : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }
}
