package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.entity.KitchenResourceType;

import java.util.Comparator;
import java.util.List;

/** Deterministic checkpoint and queue metrics used by the E4 evaluator. */
public final class EtaMetrics {

    private EtaMetrics() {
    }

    public static CheckpointMetrics forCheckpoint(
            List<OrderEtaObservation> observations,
            OrderEtaObservation.Checkpoint checkpoint,
            String cohort
    ) {
        List<OrderEtaObservation> eligible = observations.stream()
                .filter(value -> value.checkpoint() == checkpoint)
                .filter(value -> cohort == null || cohort.equals(value.cohort()))
                .toList();
        List<Long> errors = eligible.stream()
                .filter(OrderEtaObservation::forecastAvailable)
                .map(OrderEtaObservation::signedErrorSeconds)
                .filter(value -> value != null)
                .toList();
        if (errors.isEmpty()) {
            return new CheckpointMetrics(
                    checkpoint,
                    eligible.size(),
                    0,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null
            );
        }
        double mae = errors.stream()
                .mapToLong(value -> Math.abs(value))
                .average()
                .orElse(0.0);
        double rmse = Math.sqrt(errors.stream()
                .mapToDouble(value -> (double) value * value)
                .average()
                .orElse(0.0));
        double signed = errors.stream().mapToLong(Long::longValue)
                .average().orElse(0.0);
        List<Double> absolute = errors.stream()
                .map(value -> (double) Math.abs(value))
                .sorted()
                .toList();
        return new CheckpointMetrics(
                checkpoint,
                eligible.size(),
                errors.size(),
                mae,
                rmse,
                signed,
                percentile(absolute, 0.50),
                percentile(absolute, 0.95),
                errors.size() / (double) eligible.size()
        );
    }

    public static double eventObservationMean(
            List<DiscreteEventKitchenSimulator.QueueObservation> observations,
            KitchenResourceType resource,
            long windowStartSeconds,
            long windowEndSeconds
    ) {
        validateWindow(windowStartSeconds, windowEndSeconds);
        return observations.stream()
                .filter(value -> value.resource() == resource)
                .filter(value -> value.observedAtSeconds() >= windowStartSeconds)
                .filter(value -> value.observedAtSeconds() <= windowEndSeconds)
                .mapToInt(DiscreteEventKitchenSimulator.QueueObservation::queueLength)
                .average()
                .orElse(0.0);
    }

    public static double timeWeightedMean(
            List<DiscreteEventKitchenSimulator.QueueObservation> observations,
            KitchenResourceType resource,
            long windowStartSeconds,
            long windowEndSeconds
    ) {
        validateWindow(windowStartSeconds, windowEndSeconds);
        if (windowStartSeconds == windowEndSeconds) {
            return 0.0;
        }
        List<DiscreteEventKitchenSimulator.QueueObservation> values =
                observations.stream()
                        .filter(value -> value.resource() == resource)
                        .sorted(Comparator.comparingLong(
                                DiscreteEventKitchenSimulator.QueueObservation
                                        ::observedAtSeconds
                        ))
                        .toList();
        if (values.isEmpty()) {
            return 0.0;
        }
        double weighted = 0.0;
        long covered = 0L;
        int current = 0;
        long cursor = windowStartSeconds;
        for (DiscreteEventKitchenSimulator.QueueObservation observation : values) {
            long time = observation.observedAtSeconds();
            if (time <= windowStartSeconds) {
                current = observation.queueLength();
                continue;
            }
            if (time > windowEndSeconds) {
                break;
            }
            long duration = time - cursor;
            if (duration > 0L) {
                weighted += (double) current * duration;
                covered = Math.addExact(covered, duration);
            }
            current = observation.queueLength();
            cursor = time;
        }
        if (cursor < windowEndSeconds) {
            long duration = windowEndSeconds - cursor;
            weighted += (double) current * duration;
            covered = Math.addExact(covered, duration);
        }
        return covered == 0L ? 0.0 : weighted / covered;
    }

    private static double percentile(List<Double> values, double quantile) {
        int index = (int) Math.ceil(quantile * values.size()) - 1;
        return values.get(Math.max(0, Math.min(index, values.size() - 1)));
    }

    private static void validateWindow(long start, long end) {
        if (start < 0L || end < start) {
            throw new IllegalArgumentException("Invalid measurement window");
        }
    }

    public record CheckpointMetrics(
            OrderEtaObservation.Checkpoint checkpoint,
            int eligibleForecasts,
            int availableForecasts,
            Double maeSeconds,
            Double rmseSeconds,
            Double meanSignedErrorSeconds,
            Double medianAbsoluteErrorSeconds,
            Double p95AbsoluteErrorSeconds,
            Double coverage
    ) {
    }
}
