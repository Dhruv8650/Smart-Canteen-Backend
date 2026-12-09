package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.experiment.ExperimentWorkload;

import java.util.Objects;

/** Frozen order-level completion forecast captured at a simulator checkpoint. */
public record OrderEtaObservation(
        String scenarioId,
        long seed,
        ExperimentalModel model,
        String traceId,
        String orderId,
        String cohort,
        Checkpoint checkpoint,
        int checkpointSequence,
        long observedAtSeconds,
        Long predictedOrderReadySeconds,
        Long actualOrderCompletionSeconds,
        boolean forecastAvailable,
        String unavailabilityReason,
        Long signedErrorSeconds,
        Long absoluteErrorSeconds
) {
    public OrderEtaObservation {
        Objects.requireNonNull(scenarioId, "scenarioId");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(cohort, "cohort");
        Objects.requireNonNull(checkpoint, "checkpoint");
        if (observedAtSeconds < 0L) {
            throw new IllegalArgumentException("observation time must be nonnegative");
        }
        if (predictedOrderReadySeconds != null
                && predictedOrderReadySeconds < 0L) {
            throw new IllegalArgumentException(
                    "predicted ready time must be nonnegative"
            );
        }
        if (actualOrderCompletionSeconds != null
                && actualOrderCompletionSeconds < observedAtSeconds) {
            throw new IllegalArgumentException(
                    "actual completion cannot precede the observation"
            );
        }
        if (forecastAvailable != (predictedOrderReadySeconds != null)) {
            throw new IllegalArgumentException(
                    "forecast availability must match predicted timestamp"
            );
        }
        if (forecastAvailable && unavailabilityReason != null) {
            throw new IllegalArgumentException(
                    "available forecasts cannot have an unavailability reason"
            );
        }
        if (!forecastAvailable && unavailabilityReason == null) {
            throw new IllegalArgumentException(
                    "unavailable forecasts require a reason"
            );
        }
        if (signedErrorSeconds == null && absoluteErrorSeconds != null
                || signedErrorSeconds != null && absoluteErrorSeconds == null) {
            throw new IllegalArgumentException(
                    "ETA errors must be supplied together"
            );
        }
        if (signedErrorSeconds != null
                && absoluteErrorSeconds.longValue()
                != Math.abs(signedErrorSeconds.longValue())) {
            throw new IllegalArgumentException(
                    "absolute ETA error is inconsistent"
            );
        }
    }

    public enum Checkpoint {
        ORDER_ARRIVAL,
        FIRST_DISPATCH,
        FIRST_START,
        NON_FINAL_COMPLETION
    }

    public static OrderEtaObservation frozen(
            ExperimentWorkload workload,
            ExperimentalModel model,
            ExperimentWorkload.WorkloadRow orderRow,
            Checkpoint checkpoint,
            int sequence,
            long observedAtSeconds,
            Long predictedOrderReadySeconds,
            String unavailabilityReason,
            Long actualOrderCompletionSeconds
    ) {
        boolean available = predictedOrderReadySeconds != null;
        Long signed = available && actualOrderCompletionSeconds != null
                ? Math.subtractExact(
                actualOrderCompletionSeconds,
                predictedOrderReadySeconds
        )
                : null;
        Long absolute = signed == null ? null : Math.abs(signed);
        return new OrderEtaObservation(
                workload.scenarioId(),
                workload.seed(),
                model,
                workload.traceId(),
                orderRow.orderId(),
                orderRow.cohort(),
                checkpoint,
                sequence,
                observedAtSeconds,
                predictedOrderReadySeconds,
                actualOrderCompletionSeconds,
                available,
                unavailabilityReason,
                signed,
                absolute
        );
    }

    public OrderEtaObservation withActualCompletion(long actualSeconds) {
        Long signed = predictedOrderReadySeconds == null
                ? null
                : Math.subtractExact(
                actualSeconds,
                predictedOrderReadySeconds
        );
        return new OrderEtaObservation(
                scenarioId,
                seed,
                model,
                traceId,
                orderId,
                cohort,
                checkpoint,
                checkpointSequence,
                observedAtSeconds,
                predictedOrderReadySeconds,
                actualSeconds,
                forecastAvailable,
                unavailabilityReason,
                signed,
                signed == null ? null : Math.abs(signed)
        );
    }
}
