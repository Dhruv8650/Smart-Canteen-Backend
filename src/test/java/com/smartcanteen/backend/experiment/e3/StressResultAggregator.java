package com.smartcanteen.backend.experiment.e3;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Verifies and aggregates independently generated stress batches. */
public final class StressResultAggregator {

    private StressResultAggregator() {
    }

    public static AggregateResult aggregate(
            Path batchRoot,
            Path outputRoot,
            int expectedRunCount,
            boolean allowOverwrite
    ) throws IOException {
        Path summaryPath = outputRoot.resolve("stress-summary.csv");
        Path manifestPath = outputRoot.resolve("stress-manifest.json");
        if (!allowOverwrite && (Files.exists(summaryPath) || Files.exists(manifestPath))) {
            throw new IllegalStateException(
                    "Stress aggregate already exists: " + outputRoot
            );
        }
        List<Row> rows = new ArrayList<>();
        String header = null;
        try (Stream<Path> paths = Files.walk(batchRoot)) {
            for (Path path : paths.filter(Files::isRegularFile)
                    .filter(value -> "stress-summary.csv".equals(
                            value.getFileName().toString()
                    )).sorted().toList()) {
                List<String> lines = Files.readAllLines(
                        path,
                        StandardCharsets.UTF_8
                );
                if (lines.isEmpty()) {
                    throw new IllegalStateException("Empty stress summary " + path);
                }
                if (header == null) {
                    header = lines.get(0);
                } else if (!header.equals(lines.get(0))) {
                    throw new IllegalStateException(
                            "Incompatible stress summary header " + path
                    );
                }
                for (String line : lines.subList(1, lines.size())) {
                    if (!line.isBlank()) {
                        rows.add(Row.parse(line, path));
                    }
                }
            }
        }
        if (header == null || rows.isEmpty()) {
            throw new IllegalStateException("No stress batch summaries found");
        }
        Map<String, String> workloadChecksums = new LinkedHashMap<>();
        Set<String> runKeys = new LinkedHashSet<>();
        for (Row row : rows) {
            if (!runKeys.add(row.key())) {
                throw new IllegalStateException("Duplicate stress run " + row.key());
            }
            String previous = workloadChecksums.putIfAbsent(
                    row.traceId(),
                    row.workloadChecksum()
            );
            if (previous != null && !previous.equals(row.workloadChecksum())) {
                throw new IllegalStateException(
                        "Workload checksum mismatch for " + row.traceId()
                );
            }
        }
        if (expectedRunCount > 0 && rows.size() != expectedRunCount) {
            throw new IllegalStateException(
                    "Expected " + expectedRunCount + " stress runs but found "
                            + rows.size()
            );
        }
        rows.sort(Comparator.comparing(Row::key));
        Files.createDirectories(outputRoot);
        StringBuilder csv = new StringBuilder(header).append('\n');
        rows.forEach(row -> csv.append(row.raw()).append('\n'));
        Files.writeString(summaryPath, csv.toString(), StandardCharsets.UTF_8);
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", "e4c-stress-aggregate-v1");
        manifest.put("runCount", rows.size());
        manifest.put("workloadCount", workloadChecksums.size());
        manifest.put("workloadChecksums", workloadChecksums);
        manifest.put("summaryChecksum", sha256(summaryPath));
        manifest.put("verifiedUniqueRunKeys", true);
        manifest.put("verifiedSharedWorkloadChecksums", true);
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(
                manifestPath.toFile(),
                manifest
        );
        return new AggregateResult(
                summaryPath,
                manifestPath,
                rows.size(),
                workloadChecksums.size()
        );
    }

    private static String sha256(Path path) throws IOException {
        try {
            return java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(Files.readAllBytes(path))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public record AggregateResult(
            Path summaryPath,
            Path manifestPath,
            int runCount,
            int workloadCount
    ) {
    }

    private record Row(
            String raw,
            String scenarioId,
            String seed,
            String traceId,
            String model,
            String track,
            String workloadChecksum
    ) {
        private static Row parse(String raw, Path source) {
            List<String> values = parseCsv(raw);
            if (values.size() < 6) {
                throw new IllegalStateException(
                        "Malformed stress summary row in " + source
                );
            }
            return new Row(
                    raw,
                    values.get(0),
                    values.get(1),
                    values.get(2),
                    values.get(3),
                    values.get(4),
                    values.get(5)
            );
        }

        private String key() {
            return scenarioId + "|" + seed + "|" + traceId + "|"
                    + model + "|" + track;
        }

        private static List<String> parseCsv(String line) {
            List<String> values = new ArrayList<>();
            StringBuilder value = new StringBuilder();
            boolean quoted = false;
            for (int index = 0; index < line.length(); index++) {
                char character = line.charAt(index);
                if (character == '"') {
                    if (quoted && index + 1 < line.length()
                            && line.charAt(index + 1) == '"') {
                        value.append('"');
                        index++;
                    } else {
                        quoted = !quoted;
                    }
                } else if (character == ',' && !quoted) {
                    values.add(value.toString());
                    value.setLength(0);
                } else {
                    value.append(character);
                }
            }
            values.add(value.toString());
            return values;
        }
    }
}
