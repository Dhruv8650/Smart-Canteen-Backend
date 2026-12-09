package com.smartcanteen.backend.experiment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.SplittableRandom;

public final class DeterministicTrace {
    private final long seed;
    private final SplittableRandom random;

    public DeterministicTrace(long seed) {
        this.seed = seed;
        this.random = new SplittableRandom(seed);
    }

    public long seed() {
        return seed;
    }

    public double nextDouble() {
        return random.nextDouble();
    }

    public int nextInt(int bound) {
        if (bound <= 0) {
            throw new IllegalArgumentException("Bound must be positive");
        }
        return random.nextInt(bound);
    }

    public String traceId(String scenarioId) {
        return "e2-" + scenarioId.toLowerCase() + "-" + seed;
    }

    public static String stableId(String prefix, long seed, int sequence) {
        return prefix + "-" + seed + "-" + String.format("%05d", sequence);
    }

    public static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    digest.digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
