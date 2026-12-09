package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.experiment.ExperimentWorkload;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalLong;

/** Track A chronological prediction replay. */
public final class PredictionReplayRunner {

    public ReplayResult run(
            ExperimentWorkload workload,
            ExperimentalModelAdapter adapter
    ) {
        List<ExperimentWorkload.WorkloadRow> rows = workload.rows().stream()
                .sorted(Comparator
                        .comparingLong(ExperimentWorkload.WorkloadRow::arrivalSeconds)
                        .thenComparing(ExperimentWorkload.WorkloadRow::orderId)
                        .thenComparing(ExperimentWorkload.WorkloadRow::orderItemId))
                .toList();
        long virtualSeconds = 0L;
        List<PredictionObservation> observations = new java.util.ArrayList<>();

        for (ExperimentWorkload.WorkloadRow row : rows) {
            virtualSeconds = Math.max(virtualSeconds, row.arrivalSeconds());
            ExperimentWorkload.SchedulingInput input = toInput(row);
            OptionalLong learned = adapter.learnedEstimate(input);
            long predicted = adapter.predictSeconds(input, virtualSeconds);
            long predictionTime = virtualSeconds;
            adapter.dispatch(input, predictionTime, predicted);
            adapter.start(input, predictionTime);
            virtualSeconds = Math.addExact(
                    virtualSeconds,
                    row.actualTotalDurationSeconds()
            );
            adapter.complete(input, virtualSeconds);

            BigDecimal actualPerItem = row.actualPerItemDurationSeconds();
            BigDecimal error = BigDecimal.valueOf(
                    row.actualTotalDurationSeconds()
            ).subtract(BigDecimal.valueOf(predicted));
            observations.add(new PredictionObservation(
                    row.scenarioId(),
                    row.seed(),
                    adapter.model(),
                    row.orderId(),
                    row.orderItemId(),
                    row.foodItemId(),
                    row.resource().name(),
                    row.quantity(),
                    row.cohort(),
                    predictionTime,
                    predicted,
                    BigDecimal.valueOf(predicted)
                            .divide(BigDecimal.valueOf(row.quantity()), 6,
                                    java.math.RoundingMode.HALF_UP),
                    learned.isPresent() ? "LEARNED" : "FALLBACK",
                    row.actualTotalDurationSeconds(),
                    actualPerItem,
                    error,
                    error.abs(),
                    error.multiply(error)
            ));
        }

        return new ReplayResult(adapter.model(), List.copyOf(observations));
    }

    private ExperimentWorkload.SchedulingInput toInput(
            ExperimentWorkload.WorkloadRow row
    ) {
        return new ExperimentWorkload.SchedulingInput(
                row.experimentId(),
                row.scenarioId(),
                row.traceId(),
                row.seed(),
                row.cohort(),
                row.orderId(),
                row.orderItemId(),
                row.foodItemId(),
                row.foodCategory(),
                row.itemType(),
                row.resource(),
                row.quantity(),
                row.arrivalSeconds(),
                row.eligibilitySeconds(),
                row.initialPerItemEstimateSeconds(),
                row.initialTotalPredictionSeconds(),
                row.scenarioChangePoint(),
                row.arrivalBurst(),
                row.priorityStatus(),
                row.priorityTotalPrepTimeMinutes(),
                row.priorityCreatedSeconds(),
                row.orderItemCount()
        );
    }

    public record ReplayResult(
            ExperimentalModel model,
            List<PredictionObservation> observations
    ) {
        public List<PredictionObservation> measuredObservations() {
            return observations.stream()
                    .filter(observation -> "MEASURED".equals(
                            observation.cohort()
                    ))
                    .toList();
        }
    }

    public record PredictionObservation(
            String scenarioId,
            long seed,
            ExperimentalModel model,
            String orderId,
            String orderItemId,
            String foodItemId,
            String resource,
            int quantity,
            String cohort,
            long predictionSeconds,
            long predictedTotalDurationSeconds,
            BigDecimal predictedPerItemDurationSeconds,
            String estimateSource,
            long actualTotalDurationSeconds,
            BigDecimal actualPerItemDurationSeconds,
            BigDecimal signedErrorSeconds,
            BigDecimal absoluteErrorSeconds,
            BigDecimal squaredErrorSeconds
    ) {
    }
}
