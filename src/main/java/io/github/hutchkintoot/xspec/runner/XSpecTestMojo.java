package io.github.hutchkintoot.xspec.runner;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import io.github.hutchkintoot.xspec.runner.coverage.CoberturaWriter;
import io.github.hutchkintoot.xspec.runner.coverage.CoverageAggregator;
import net.sf.saxon.s9api.SaxonApiException;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

/**
 * Runs XSpec tests for XSLT and Schematron, several files at a time, and writes JUnit XML results, optional
 * HTML reports and optional Cobertura XML coverage.
 */
@Mojo(name = "test", defaultPhase = LifecyclePhase.TEST, threadSafe = true)
public class XSpecTestMojo extends AbstractMojo {

    /** Folder searched for XSpec files. */
    @Parameter(property = "xspec.testSourceDirectory", defaultValue = "${project.basedir}/src/test/xspec")
    private File testSourceDirectory;

    /**
     * Glob patterns, relative to {@code testSourceDirectory}, of the files to run. Default: {@code **}{@code /*.xspec}.
     * Comma-separated with the property.
     */
    @Parameter(property = "xspec.includes")
    private List<String> includes;

    /** Glob patterns, relative to {@code testSourceDirectory}, of files not to run. Comma-separated with the property. */
    @Parameter(property = "xspec.excludes")
    private List<String> excludes;

    /**
     * Runs only matching files: comma-separated names ({@code transform}, {@code transform.xspec}) or globs on
     * the relative path ({@code orders/**}).
     */
    @Parameter(property = "xspec.test")
    private String test;

    /**
     * How many XSpec files run at the same time: a number, or a multiple of the CPU cores such as {@code 1C} or
     * {@code 0.5C}.
     */
    @Parameter(property = "xspec.threads", defaultValue = "1C")
    private String threads;

    @Parameter(property = "xspec.skip", defaultValue = "false")
    private boolean skip;

    @Parameter(property = "skipTests", defaultValue = "false")
    private boolean skipTests;

    @Parameter(property = "maven.test.skip", defaultValue = "false")
    private boolean mavenTestSkip;

    /** Do not fail the build when tests fail or cannot run. */
    @Parameter(property = "xspec.testFailureIgnore", defaultValue = "${maven.test.failure.ignore}")
    private boolean testFailureIgnore;

    /**
     * Stop at the first XSpec file that fails or cannot run: files not yet started are not run and are reported
     * as skipped. Files already running on other threads finish.
     */
    @Parameter(property = "xspec.failFast", defaultValue = "false")
    private boolean failFast;

    /** Fail the build when no XSpec file is found. */
    @Parameter(property = "xspec.failIfNoTests", defaultValue = "false")
    private boolean failIfNoTests;

    /** Where {@code junit/}, {@code html/} and {@code coverage/} are written. */
    @Parameter(property = "xspec.reportsDirectory", defaultValue = "${project.build.directory}/xspec-reports")
    private File reportsDirectory;

    /** Unpacked XSpec and intermediate files. */
    @Parameter(property = "xspec.workDirectory", defaultValue = "${project.build.directory}/xspec")
    private File workDirectory;

    /** Also write XSpec's HTML reports (and HTML coverage reports when coverage is on). */
    @Parameter(property = "xspec.htmlReports", defaultValue = "true")
    private boolean htmlReports;

    /**
     * Ask XSpec to time each scenario, which gives JUnit test cases a time. Needs {@code saxon:timestamp()};
     * turned off automatically when the Saxon edition in use does not provide it.
     */
    @Parameter(property = "xspec.measureTime", defaultValue = "true")
    private boolean measureTime;

    /** Collect coverage of XSLT tests and write {@code coverage/cobertura.xml}. */
    @Parameter(property = "xspec.coverage", defaultValue = "false")
    private boolean coverage;

    /**
     * Folders holding the stylesheets whose coverage is reported. Stylesheets here that no test reaches are
     * reported as not covered. Default: {@code src/main}. Comma-separated with the property.
     */
    @Parameter(property = "xspec.coverageSourceDirectories")
    private List<File> coverageSourceDirectories;

    /** Glob patterns, relative to a coverage source folder, of stylesheets to report. Default: {@code **}{@code /*.xsl}, {@code **}{@code /*.xslt}. */
    @Parameter(property = "xspec.coverageIncludes")
    private List<String> coverageIncludes;

    @Parameter(property = "xspec.coverageExcludes")
    private List<String> coverageExcludes;

    /** XML catalog files used to resolve URIs in tests and stylesheets. Comma-separated with the property. */
    @Parameter(property = "xspec.catalogs")
    private List<File> catalogs;

    /**
     * Class names of Saxon initializers ({@code net.sf.saxon.lib.Initializer}) to run on the processor before any
     * stylesheet is compiled, like Saxon's {@code -init:} option. Libraries use them to register extension
     * functions. The classes are loaded from the plugin's dependencies. Comma-separated with the property.
     */
    @Parameter(property = "xspec.initializers")
    private List<String> initializers;

    /**
     * A Saxon configuration file the processor is built from, to set Saxon features and resources. The
     * plugin's own settings (catalogs, initializers, line numbering for coverage) are applied on top of it.
     */
    @Parameter(property = "xspec.configurationFile")
    private File configurationFile;

    /**
     * Which Saxon edition to use: {@code auto} uses Saxon-PE or Saxon-EE when it is added to the plugin's
     * dependencies (with a licence), and Saxon-HE otherwise; {@code HE} always uses Saxon-HE. Ignored when
     * {@code configurationFile} is set: the file decides.
     */
    @Parameter(property = "xspec.saxonEdition", defaultValue = "auto")
    private String saxonEdition;

    /** The Saxon-PE/EE licence file. Default: Saxon's own search for {@code saxon-license.lic}. */
    @Parameter(property = "xspec.licenseFileLocation")
    private File licenseFileLocation;

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Parameter(defaultValue = "${plugin}", readonly = true, required = true)
    private PluginDescriptor plugin;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip || skipTests || mavenTestSkip) {
            getLog().info("Tests are skipped.");
            return;
        }

        int maxThreads;
        try {
            maxThreads = parseThreads(threads);
        } catch (IllegalArgumentException e) {
            throw new MojoExecutionException(e.getMessage(), e);
        }

        Path testDir = testSourceDirectory.toPath().toAbsolutePath().normalize();
        List<XSpecTest> tests;
        try {
            tests = TestDiscovery.discover(testDir,
                    includes == null || includes.isEmpty() ? List.of("**/*.xspec") : includes,
                    excludes,
                    test == null ? List.of() : Arrays.asList(test.split(",")),
                    msg -> getLog().warn(msg));
        } catch (IOException e) {
            throw new MojoExecutionException("Cannot search " + testDir + " for XSpec files", e);
        }
        if (tests.isEmpty()) {
            String msg = "No XSpec files found in " + testDir;
            if (failIfNoTests) {
                throw new MojoFailureException(msg);
            }
            getLog().info(msg);
            return;
        }

        Path work = workDirectory.toPath().toAbsolutePath().normalize();
        XSpecDistribution xspec = unpackXSpec(work.resolve("home"));
        Path basedir = project.getBasedir().toPath();
        SaxonEnvironment env;
        try {
            env = new SaxonEnvironment(xspec, new SaxonEnvironment.Settings(coverage,
                    catalogs == null ? List.of() : catalogs.stream()
                            .map(f -> basedir.resolve(f.toPath()).normalize()).toList(),
                    initializers,
                    configurationFile == null ? null : basedir.resolve(configurationFile.toPath()).normalize(),
                    SaxonEnvironment.Edition.parse(saxonEdition),
                    licenseFileLocation == null ? null : basedir.resolve(licenseFileLocation.toPath()).normalize()));
        } catch (IllegalArgumentException e) {
            throw new MojoExecutionException(e.getMessage(), e);
        } catch (SaxonApiException e) {
            throw new MojoExecutionException("Cannot set up Saxon: " + e.getMessage(), e);
        }

        Path absoluteBasedir = basedir.toAbsolutePath().normalize();
        List<Path> coverageDirs = (coverageSourceDirectories == null || coverageSourceDirectories.isEmpty())
                ? List.of(absoluteBasedir.resolve("src/main"))
                : coverageSourceDirectories.stream().map(f -> absoluteBasedir.resolve(f.toPath()).normalize())
                        .toList();
        Predicate<Path> coverageScope = coverageScope(coverageDirs, xspec.home(), work);
        List<Path> coverageStylesheets = List.of();
        if (coverage) {
            try {
                coverageStylesheets = CoverageAggregator.listStylesheets(coverageDirs, coverageScope);
            } catch (IOException e) {
                throw new MojoExecutionException("Cannot list the stylesheets in " + coverageDirs, e);
            }
        }

        boolean timing = measureTime && timestampAvailable(env);
        XSpecRunner runner = new XSpecRunner(env, new XSpecRunner.Options(work.resolve("work"),
                reportsDirectory.toPath().toAbsolutePath().normalize(), htmlReports, coverage, timing, hostname(),
                coverageStylesheets.stream().map(p -> p.toUri().toString()).toList()));
        CoverageAggregator aggregator = coverage
                ? new CoverageAggregator(env, coverageScope, msg -> getLog().warn(msg))
                : null;

        Path timingsFile = work.resolve(TIMINGS_FILE);
        Map<String, Double> timings = RunOrder.load(timingsFile);
        int threadCount = Math.min(maxThreads, tests.size());
        printHeader(tests.size(), threadCount, env.describe());
        ExecutorService pool = newPool(threadCount);
        try {
            long start = System.nanoTime();
            List<TestResult> results = runAll(runner, aggregator, RunOrder.order(tests, timings), pool);
            double wallSeconds = (System.nanoTime() - start) / 1e9;
            try {
                RunOrder.save(timingsFile, timings, results);
            } catch (IOException e) {
                getLog().debug("Cannot write " + timingsFile + ": " + e.getMessage());
            }

            CoberturaWriter.Summary coverageSummary = aggregator != null
                    ? writeCoverage(aggregator, coverageStylesheets, pool)
                    : null;
            Path index = htmlReports ? writeIndex(results, coverageSummary, wallSeconds) : null;
            summarise(runner, results, coverageSummary, wallSeconds, index);
        } finally {
            pool.shutdownNow();
        }
    }

    /** In the work folder: how long each file took, so that the next run starts the slowest first. */
    static final String TIMINGS_FILE = "timings.properties";

    /** Writes {@code html/index.html}; a failure here is logged and does not change the build result. */
    private Path writeIndex(List<TestResult> results, CoberturaWriter.Summary coverageSummary, double wallSeconds) {
        try {
            return HtmlIndexWriter.write(reportsDirectory.toPath().toAbsolutePath().normalize().resolve("html"),
                    project.getBasedir().toPath(), results, coverageSummary, wallSeconds);
        } catch (IOException e) {
            getLog().warn("Cannot write the HTML index: " + e.getMessage());
            return null;
        }
    }

    private XSpecDistribution unpackXSpec(Path home) throws MojoExecutionException {
        Artifact zip = plugin.getArtifacts().stream()
                .filter(a -> "io.xspec".equals(a.getGroupId()) && "xspec".equals(a.getArtifactId())
                        && "zip".equals(a.getType()))
                .findFirst()
                .orElseThrow(() -> new MojoExecutionException(
                        "The XSpec distribution (io.xspec:xspec:zip:enduser-files) is missing from the plugin's dependencies"));
        try {
            getLog().debug("Using XSpec " + zip.getVersion() + " from " + zip.getFile());
            return XSpecDistribution.unpack(zip.getFile().toPath(), home);
        } catch (IOException e) {
            throw new MojoExecutionException("Cannot unpack XSpec " + zip.getFile(), e);
        }
    }

    /** Compiles a one-line stylesheet to find out whether {@code saxon:timestamp()} exists in this edition. */
    private boolean timestampAvailable(SaxonEnvironment env) {
        String xsl = "<xsl:stylesheet version='3.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform' "
                + "xmlns:saxon='http://saxon.sf.net/'><xsl:template name='xsl:initial-template'>"
                + "<xsl:sequence select=\"function-available('saxon:timestamp', 0)\"/></xsl:template></xsl:stylesheet>";
        try {
            var exec = env.newCompiler().compile(new javax.xml.transform.stream.StreamSource(new java.io.StringReader(xsl)));
            boolean available = exec.load30().callTemplate(null).itemAt(0).getStringValue().equals("true");
            if (!available) {
                getLog().debug("saxon:timestamp() is not available; JUnit test cases get no times");
            }
            return available;
        } catch (Exception e) {
            getLog().debug("Cannot check for saxon:timestamp(); JUnit test cases get no times", e);
            return false;
        }
    }

    private static ExecutorService newPool(int threadCount) {
        return Executors.newFixedThreadPool(threadCount, new java.util.concurrent.ThreadFactory() {
            private final AtomicInteger n = new AtomicInteger();

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "xspec-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            }
        });
    }

    /**
     * Runs {@code tests} on {@code pool}, starting them in the given order. A run's coverage trace is added to
     * {@code aggregator} (if not {@code null}) on the run's own thread as soon as the run ends.
     */
    private List<TestResult> runAll(XSpecRunner runner, CoverageAggregator aggregator, List<XSpecTest> tests,
            ExecutorService pool) throws MojoExecutionException {
        CompletionService<TestResult> completion = new ExecutorCompletionService<>(pool);
        AtomicReference<XSpecTest> firstFailure = new AtomicReference<>();
        try {
            for (XSpecTest t : tests) {
                completion.submit(() -> {
                    XSpecTest failed = firstFailure.get();
                    if (failFast && failed != null) {
                        return runner.skipAfterFailure(t, "Not run: fail-fast after a failure in " + failed);
                    }
                    TestResult result = runner.run(t);
                    if (aggregator != null && result.coverageTrace() != null) {
                        aggregator.addTrace(result.coverageTrace());
                    }
                    if (failFast && !result.successful()) {
                        firstFailure.compareAndSet(null, t);
                    }
                    return result;
                });
            }
            List<TestResult> results = new ArrayList<>(tests.size());
            for (int i = 0; i < tests.size(); i++) {
                TestResult result = completion.take().get();
                report(runner, result);
                results.add(result);
            }
            results.sort(Comparator.comparing(r -> r.test().relativePath()));
            long notRun = results.stream().filter(TestResult::skippedAfterFailure).count();
            if (notRun > 0) {
                getLog().warn(String.format(Locale.ROOT,
                        "Fail-fast: %d XSpec file%s not run after a failure in %s", notRun,
                        notRun == 1 ? "" : "s", firstFailure.get()));
            }
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Interrupted while running XSpec tests", e);
        } catch (ExecutionException e) {
            throw new MojoExecutionException("XSpec run failed", e.getCause());
        }
    }

    /** Logs one finished file in one go, so output from parallel runs does not interleave. */
    private void report(XSpecRunner runner, TestResult r) {
        if (r.skippedAfterFailure()) {
            getLog().debug(r.unsupported() + ": " + r.test());
            return;
        }
        if (r.unsupported() != null) {
            getLog().warn("Skipped " + r.test() + ": " + r.unsupported());
            return;
        }
        String line = String.format(Locale.ROOT, "Tests run: %d, Failures: %d, Errors: %d, Skipped: %d, "
                + "Time elapsed: %.3f s%s - in %s", r.tests(), r.failures(), r.errors(), r.skipped(), r.seconds(),
                r.successful() ? "" : " <<< FAILURE!", r.test());
        StringBuilder block = new StringBuilder(line);
        if (r.error() != null) {
            block.append(System.lineSeparator()).append("  ").append(r.error().replace("\n", "\n  "));
        }
        if (r.cause() != null && XSpecRunner.unexpected(r.cause())) {
            block.append(System.lineSeparator()).append("  ")
                    .append(topFrames(r.cause(), STACK_FRAMES).replace("\n", "\n  "))
                    .append(System.lineSeparator()).append("  (full stack trace in ")
                    .append(runner.junitFile(r.test())).append(')');
        }
        boolean showMessages = !r.successful() && r.messages() != null && !r.messages().isBlank();
        if (showMessages) {
            block.append(System.lineSeparator()).append("  Output:").append(System.lineSeparator()).append("  ")
                    .append(r.messages().strip().replace("\n", "\n  "));
        }
        if (r.successful()) {
            getLog().info(block);
            if (r.messages() != null && !r.messages().isBlank() && getLog().isDebugEnabled()) {
                getLog().debug("Output of " + r.test() + ":" + System.lineSeparator() + r.messages().strip());
            }
        } else {
            getLog().error(block);
            if (r.cause() != null && getLog().isDebugEnabled()) {
                getLog().debug("Stack trace for " + r.test() + ":", r.cause());
            }
        }
    }

    /** How many stack frames of an unexpected exception are shown at error level. */
    private static final int STACK_FRAMES = 5;

    /** The innermost cause's class, message and first {@code frames} stack frames. */
    static String topFrames(Throwable e, int frames) {
        Throwable root = XSpecRunner.rootCause(e);
        StringBuilder out = new StringBuilder(root.toString());
        StackTraceElement[] trace = root.getStackTrace();
        for (int i = 0; i < Math.min(frames, trace.length); i++) {
            out.append("\n    at ").append(trace[i]);
        }
        if (trace.length > frames) {
            out.append("\n    ... ").append(trace.length - frames).append(" more");
        }
        return out.toString();
    }

    private void printHeader(int files, int threadCount, String saxon) {
        getLog().info("");
        getLog().info("-------------------------------------------------------");
        getLog().info(" X S P E C   T E S T S");
        getLog().info("-------------------------------------------------------");
        getLog().info(String.format(Locale.ROOT, "Running %d XSpec file%s on %d thread%s with %s", files,
                files == 1 ? "" : "s", threadCount, threadCount == 1 ? "" : "s", saxon));
    }

    /**
     * Adds the stylesheets in the coverage scope that no test reached to {@code aggregator}'s traces and writes the
     * Cobertura report.
     */
    private CoberturaWriter.Summary writeCoverage(CoverageAggregator aggregator, List<Path> stylesheets,
            ExecutorService pool) throws MojoExecutionException {
        Path basedir = project.getBasedir().toPath().toAbsolutePath().normalize();
        try {
            aggregator.addUncovered(stylesheets, pool);
            Path out = reportsDirectory.toPath().resolve("coverage").resolve("cobertura.xml");
            CoberturaWriter.Summary summary = CoberturaWriter.write(aggregator.lines(), basedir, out,
                    plugin.getVersion(), System.currentTimeMillis());
            getLog().info("Coverage report: " + out);
            return summary;
        } catch (IOException e) {
            throw new MojoExecutionException("Cannot write the coverage report", e);
        }
    }

    private Predicate<Path> coverageScope(List<Path> sourceDirs, Path xspecHome, Path work) {
        List<PathMatcher> include = TestDiscovery.globs(coverageIncludes == null || coverageIncludes.isEmpty()
                ? List.of("**/*.xsl", "**/*.xslt") : coverageIncludes);
        List<PathMatcher> exclude = TestDiscovery.globs(coverageExcludes);
        Path workDir = work.toAbsolutePath().normalize();
        Path home = xspecHome.toAbsolutePath().normalize();
        return file -> {
            Path f = file.toAbsolutePath().normalize();
            if (f.startsWith(home) || f.startsWith(workDir)) {
                return false;
            }
            for (Path dir : sourceDirs) {
                if (f.startsWith(dir)) {
                    Path rel = dir.relativize(f);
                    return include.stream().anyMatch(m -> m.matches(rel))
                            && exclude.stream().noneMatch(m -> m.matches(rel));
                }
            }
            return false;
        };
    }

    private void summarise(XSpecRunner runner, List<TestResult> results, CoberturaWriter.Summary coverageSummary, double wallSeconds,
            Path index) throws MojoFailureException {
        int tests = 0;
        int failures = 0;
        int errors = 0;
        int skipped = 0;
        List<TestResult> bad = new ArrayList<>();
        for (TestResult r : results) {
            tests += r.tests();
            failures += r.failures();
            errors += r.errors();
            skipped += r.skipped();
            if (!r.successful()) {
                bad.add(r);
            }
        }
        getLog().info("");
        getLog().info("Results:");
        getLog().info("");
        for (TestResult r : bad) {
            getLog().error(String.format(Locale.ROOT, "  %s: %s", r.test(), r.errors() > 0
                    ? "error: " + firstLine(r.error()) + " (see " + runner.junitFile(r.test()) + ")"
                    : r.failures() + " failed"));
        }
        if (!bad.isEmpty()) {
            getLog().info("");
        }
        long notRun = results.stream().filter(TestResult::skippedAfterFailure).count();
        String totals = String.format(Locale.ROOT, "Tests run: %d, Failures: %d, Errors: %d, Skipped: %d%s",
                tests, failures, errors, skipped,
                notRun > 0 ? ", XSpec files not run (fail-fast): " + notRun : "");
        if (bad.isEmpty()) {
            getLog().info(totals);
        } else {
            getLog().error(totals);
        }
        double fileSeconds = results.stream().mapToDouble(TestResult::seconds).sum();
        getLog().info(String.format(Locale.ROOT, "Time elapsed: %.3f s (%.3f s summed over all files)",
                wallSeconds, fileSeconds));
        if (coverageSummary != null) {
            getLog().info(String.format(Locale.ROOT, "Line coverage: %.1f%% (%d of %d lines)",
                    coverageSummary.lineRate() * 100, coverageSummary.linesCovered(), coverageSummary.linesValid()));
        }
        getLog().info("JUnit reports: " + reportsDirectory.toPath().resolve("junit"));
        if (index != null) {
            getLog().info("HTML report: " + index);
        }
        getLog().info("");

        if (!bad.isEmpty()) {
            String msg = "There are XSpec test failures. See the reports in "
                    + (index != null ? index : reportsDirectory.toPath().resolve("junit"));
            if (testFailureIgnore) {
                getLog().error(msg);
            } else {
                throw new MojoFailureException(msg);
            }
        }
    }

    private static String firstLine(String s) {
        if (s == null) {
            return "";
        }
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }

    /**
     * {@code 4} → 4; {@code 1C} → number of cores; {@code 0.5C} → half of them; never less than 1.
     *
     * @throws IllegalArgumentException if the value is not a number, or the multiple of cores is not a finite
     *                                  positive number
     */
    static int parseThreads(String value) {
        String v = value == null ? "1" : value.trim().toUpperCase(Locale.ROOT);
        try {
            if (v.endsWith("C")) {
                double factor = Double.parseDouble(v.substring(0, v.length() - 1));
                if (!Double.isFinite(factor) || factor <= 0) {
                    throw new NumberFormatException("not a finite positive number");
                }
                return (int) Math.max(1, Math.min(Integer.MAX_VALUE,
                        factor * Runtime.getRuntime().availableProcessors()));
            }
            return Math.max(1, Integer.parseInt(v));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("xspec.threads must be a number or a multiple of cores such as 1C, not '"
                    + value + "'", e);
        }
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            return null;
        }
    }
}
