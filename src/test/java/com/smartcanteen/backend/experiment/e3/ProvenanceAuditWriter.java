package com.smartcanteen.backend.experiment.e3;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** Writes a separate, transparent audit of historical experiment provenance. */
public final class ProvenanceAuditWriter {

    private ProvenanceAuditWriter() {
    }

    public static void write(Path formalRoot, Path output) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        RuntimeProvenance.Snapshot runtime = RuntimeProvenance.capture();
        JsonNode rootManifest = readIfPresent(
                formalRoot.resolve("main-manifest.json"), mapper
        );
        JsonNode independentAudit = readIfPresent(
                formalRoot.resolve("independent-audit.json"), mapper
        );
        List<String> logNames = new ArrayList<>();
        boolean logsContainBatchCommand = false;
        boolean logsContainUntruncatedMainCommand = false;
        Path logs = formalRoot.resolve("logs");
        if (Files.isDirectory(logs)) {
            try (Stream<Path> paths = Files.list(logs)) {
                for (Path path : paths.filter(Files::isRegularFile).toList()) {
                    logNames.add(path.getFileName().toString());
                    byte[] bytes = Files.readAllBytes(path);
                    String content = new String(bytes, StandardCharsets.UTF_8);
                    String unicodeContent = new String(
                            bytes,
                            StandardCharsets.UTF_16LE
                    );
                    String normalized = content.replaceAll("\\s+", "");
                    String normalizedUnicode = unicodeContent.replaceAll(
                            "\\s+", ""
                    );
                    logsContainBatchCommand |= normalized.contains(
                            "phase.e4.runM"
                    ) || normalizedUnicode.contains("phase.e4.runM");
                    logsContainUntruncatedMainCommand |= content.contains(
                            "-Dphase.e4.runMain"
                    ) || unicodeContent.contains("-Dphase.e4.runMain");
                }
            }
        }

        Map<String, Object> value = new LinkedHashMap<>();
        value.put("schemaVersion", "e4c-provenance-audit-v1");
        value.put("runtimeObservedProvenance", Map.of(
                "sourceCommit", runtime.sourceCommit(),
                "sourceState", runtime.sourceState(),
                "statusOutput", runtime.statusOutput()
        ));
        value.put("formalArtifactPath", formalRoot.toString());
        value.put("originalWriterDefect", Map.of(
                "workloadSourceCommitWasUsed", true,
                "hardcodedExperimentalBaselineCommit", "773ddf3",
                "hardcodedSourceState", "UNCOMMITTED_WORKTREE",
                "description", "The original writer copied stale workload metadata and hardcoded an uncommitted state."
        ));
        value.put("postExecutionMetadataCorrection", Map.of(
                "performed", true,
                "sourceCommitWritten", text(rootManifest, "sourceCommit"),
                "sourceStateWritten", text(rootManifest, "sourceState"),
                "formalArtifactsWereNotRerun", true,
                "checksumsWereRefreshed", true
        ));
        value.put("independentlyVerifiableExecutionEvidence", Map.of(
                "rootManifestRunCount", number(rootManifest, "runCount"),
                "rootManifestWorkloadCount", number(rootManifest, "workloadCount"),
                "independentAuditSourceCommit", text(independentAudit, "source_commit"),
                "independentAuditFailedOrIncompleteRuns", number(
                        independentAudit, "failed_or_incomplete_runs"
                ),
                "batchLogCount", logNames.size(),
                "batchLogsContainPhaseE4RunnerEvidence", logsContainBatchCommand,
                "batchLogsContainUntruncatedMainRunnerProperty",
                logsContainUntruncatedMainCommand
        ));
        value.put("provenanceLimitations", List.of(
                "The original batch logs record runner commands and successful test summaries but do not capture git rev-parse output.",
                "Normalized manifests prove the metadata correction and checksum refresh, not the exact source tree observed by every historical JVM.",
                "The current runtime provenance is separate from the historical formal execution provenance."
        ));
        Files.createDirectories(output.toAbsolutePath().getParent());
        mapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), value);
    }

    private static JsonNode readIfPresent(Path path, ObjectMapper mapper)
            throws IOException {
        return Files.exists(path) ? mapper.readTree(path.toFile()) : null;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? "UNAVAILABLE" : value.asText();
    }

    private static Object number(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? "UNAVAILABLE" : value.numberValue();
    }
}
