package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.experiment.ExperimentWorkload;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Runtime Git provenance for reproducible experimental outputs. */
public final class RuntimeProvenance {

    private static final Pattern FULL_COMMIT = Pattern.compile("[0-9a-f]{40}");
    private static volatile Snapshot cached;

    private RuntimeProvenance() {
    }

    public static Snapshot current() {
        Snapshot value = cached;
        if (value == null) {
            value = capture();
            cached = value;
        }
        return value;
    }

    public static Snapshot capture() {
        return capture(findRepositoryRoot(Path.of(
                System.getProperty("user.dir", ".")
        )));
    }

    public static Snapshot capture(Path repositoryRoot) {
        if (repositoryRoot == null || !Files.exists(repositoryRoot.resolve(".git"))) {
            return Snapshot.unknown("Repository root was not found");
        }
        try {
            String commit = command(repositoryRoot, "rev-parse", "HEAD");
            String status = command(
                    repositoryRoot,
                    "status",
                    "--porcelain",
                    "--untracked-files=all"
            );
            String state = FULL_COMMIT.matcher(commit).matches()
                    ? (status.isBlank()
                    ? "CLEAN_COMMITTED_WORKTREE"
                    : "UNCOMMITTED_WORKTREE")
                    : "UNKNOWN";
            return new Snapshot(commit, state, status);
        } catch (Exception exception) {
            return Snapshot.unknown(exception.getMessage());
        }
    }

    public static void requireCommitted(Snapshot provenance) {
        Objects.requireNonNull(provenance, "provenance");
        if (!provenance.isVerifiedCommitted()) {
            throw new IllegalStateException(
                    "Formal experiment requires a clean committed source. "
                            + "Observed commit=" + provenance.sourceCommit()
                            + ", state=" + provenance.sourceState()
            );
        }
    }

    public static Map<String, Object> asMap(
            Snapshot snapshot,
            ExperimentWorkload workload,
            String workloadChecksum,
            String stage,
            String model,
            String observationSchemaVersion
    ) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sourceCommit", snapshot.sourceCommit());
        result.put("sourceState", snapshot.sourceState());
        result.put("sourceStatus", snapshot.statusOutput());
        result.put("workloadGeneratorVersion", "e2-workload-generator-1");
        result.put("workloadChecksum", workloadChecksum);
        result.put("experimentStage", stage);
        result.put("model", model);
        result.put("observationSchemaVersion", observationSchemaVersion);
        result.put("workloadSchemaVersion", workload.schemaVersion());
        return result;
    }

    private static Path findRepositoryRoot(Path start) {
        Path current = start.toAbsolutePath().normalize();
        while (current != null) {
            if (Files.exists(current.resolve(".git"))) {
                return current;
            }
            current = current.getParent();
        }
        return null;
    }

    private static String command(Path root, String... arguments)
            throws IOException, InterruptedException {
        String[] command = new String[arguments.length + 1];
        command[0] = "git";
        System.arraycopy(arguments, 0, command, 1, arguments.length);
        Process process = new ProcessBuilder(command)
                .directory(root.toFile())
                .redirectErrorStream(true)
                .start();
        String output = new String(
                process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8
        ).trim();
        if (process.waitFor() != 0) {
            throw new IOException(output.isBlank() ? "Git command failed" : output);
        }
        return output;
    }

    public record Snapshot(
            String sourceCommit,
            String sourceState,
            String statusOutput
    ) {
        public Snapshot {
            sourceCommit = sourceCommit == null || sourceCommit.isBlank()
                    ? "UNKNOWN"
                    : sourceCommit;
            sourceState = sourceState == null || sourceState.isBlank()
                    ? "UNKNOWN"
                    : sourceState;
            statusOutput = statusOutput == null ? "" : statusOutput;
        }

        public static Snapshot unknown(String reason) {
            return new Snapshot("UNKNOWN", "UNKNOWN", reason == null ? "" : reason);
        }

        public boolean isVerifiedCommitted() {
            return FULL_COMMIT.matcher(sourceCommit).matches()
                    && "CLEAN_COMMITTED_WORKTREE".equals(sourceState);
        }
    }
}
