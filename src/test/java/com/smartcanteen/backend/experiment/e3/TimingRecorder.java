package com.smartcanteen.backend.experiment.e3;

import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.atomic.AtomicLong;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/** Monotonic-clock instrumentation that does not affect simulation state. */
public final class TimingRecorder {

    private final long startedAtNanos = System.nanoTime();
    private final LongAdder predictionCalls = new LongAdder();
    private final LongAdder predictionNanos = new LongAdder();
    private final LongAdder schedulingCalls = new LongAdder();
    private final LongAdder schedulingNanos = new LongAdder();
    private final List<Long> schedulingSamples =
            Collections.synchronizedList(new ArrayList<>());
    private final LongAdder dispatchCalls = new LongAdder();
    private final LongAdder dispatchNanos = new LongAdder();
    private final LongAdder startCalls = new LongAdder();
    private final LongAdder startNanos = new LongAdder();
    private final LongAdder completionCalls = new LongAdder();
    private final LongAdder completionNanos = new LongAdder();
    private final AtomicLong peakHeapBytes = new AtomicLong();

    public <T> T prediction(Supplier<T> action) {
        return measure(action, predictionCalls, predictionNanos);
    }

    public <T> T scheduling(Supplier<T> action) {
        long started = System.nanoTime();
        try {
            return action.get();
        } finally {
            long elapsed = System.nanoTime() - started;
            schedulingNanos.add(elapsed);
            schedulingCalls.increment();
            schedulingSamples.add(elapsed);
            sampleHeap();
        }
    }

    public void dispatch(Runnable action) {
        measure(() -> {
            action.run();
            return null;
        }, dispatchCalls, dispatchNanos);
    }

    public void start(Runnable action) {
        measure(() -> {
            action.run();
            return null;
        }, startCalls, startNanos);
    }

    public void complete(Runnable action) {
        measure(() -> {
            action.run();
            return null;
        }, completionCalls, completionNanos);
    }

    public Snapshot snapshot() {
        return new Snapshot(
                System.nanoTime() - startedAtNanos,
                predictionCalls.sum(),
                predictionNanos.sum(),
                schedulingCalls.sum(),
                schedulingNanos.sum(),
                List.copyOf(schedulingSamples),
                dispatchCalls.sum(),
                dispatchNanos.sum(),
                startCalls.sum(),
                startNanos.sum(),
                completionCalls.sum(),
                completionNanos.sum(),
                peakHeapBytes.get()
        );
    }

    private <T> T measure(
            Supplier<T> action,
            LongAdder calls,
            LongAdder nanos
    ) {
        long started = System.nanoTime();
        try {
            return action.get();
        } finally {
            nanos.add(System.nanoTime() - started);
            calls.increment();
            sampleHeap();
        }
    }

    private void sampleHeap() {
        Runtime runtime = Runtime.getRuntime();
        long used = runtime.totalMemory() - runtime.freeMemory();
        peakHeapBytes.accumulateAndGet(used, Math::max);
    }

    public record Snapshot(
            long elapsedNanos,
            long predictionCalls,
            long predictionNanos,
            long schedulingCalls,
            long schedulingNanos,
            List<Long> schedulingSamples,
            long dispatchCalls,
            long dispatchNanos,
            long startCalls,
            long startNanos,
            long completionCalls,
            long completionNanos,
            long peakHeapBytes
    ) {
        public double schedulingMeanMicros() {
            return latencyMeanMicros(schedulingSamples);
        }

        public double schedulingMedianMicros() {
            return latencyPercentileMicros(schedulingSamples, 0.50);
        }

        public double schedulingP95Micros() {
            return latencyPercentileMicros(schedulingSamples, 0.95);
        }

        public double schedulingP99Micros() {
            return latencyPercentileMicros(schedulingSamples, 0.99);
        }

        public double schedulingMaxMicros() {
            return schedulingSamples.stream()
                    .mapToLong(Long::longValue)
                    .max()
                    .stream()
                    .mapToDouble(TimingRecorder.Snapshot::nanosToMicros)
                    .findFirst()
                    .orElse(0.0);
        }

        private static double latencyMeanMicros(List<Long> samples) {
            if (samples.isEmpty()) {
                return 0.0;
            }
            double total = samples.stream()
                    .mapToDouble(TimingRecorder.Snapshot::nanosToMicros)
                    .sum();
            return total / samples.size();
        }

        private static double latencyPercentileMicros(
                List<Long> samples,
                double percentile
        ) {
            if (samples.isEmpty()) {
                return 0.0;
            }
            List<Long> sorted = samples.stream().sorted().toList();
            int rank = Math.max(1, (int) Math.ceil(percentile * sorted.size()));
            return nanosToMicros(sorted.get(rank - 1));
        }

        public static double nanosToMicros(long nanos) {
            return nanos / 1_000.0;
        }
    }
}
