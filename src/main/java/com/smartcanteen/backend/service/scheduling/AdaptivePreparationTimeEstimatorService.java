package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.FoodItemResourceEstimate;
import com.smartcanteen.backend.entity.KitchenTaskExecution;
import com.smartcanteen.backend.repository.FoodItemRepository;
import com.smartcanteen.backend.repository.FoodItemResourceEstimateRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

@Service
public class AdaptivePreparationTimeEstimatorService {

    private final FoodItemRepository foodItems;

    private final FoodItemResourceEstimateRepository estimates;

    private final PreparationTimeEstimateService fallbackService;

    private final boolean taskExecutionEnabled;

    private final boolean adaptiveEstimationEnabled;

    private final BigDecimal learningRate;

    private final BigDecimal maxErrorSeconds;

    private final BigDecimal minEstimateSeconds;

    private final BigDecimal maxEstimateSeconds;

    public AdaptivePreparationTimeEstimatorService(
            FoodItemRepository foodItems,
            FoodItemResourceEstimateRepository estimates,
            PreparationTimeEstimateService fallbackService,

            @Value("${kitchen.task-execution.enabled:false}")
            boolean taskExecutionEnabled,

            @Value("${kitchen.task-execution.adaptive-estimation.enabled:false}")
            boolean adaptiveEstimationEnabled,

            @Value("${kitchen.task-execution.adaptive-estimation.learning-rate:0.25}")
            BigDecimal learningRate,

            @Value("${kitchen.task-execution.adaptive-estimation.max-error-seconds:300}")
            long maxErrorSeconds,

            @Value("${kitchen.task-execution.adaptive-estimation.min-estimate-seconds:1}")
            long minEstimateSeconds,

            @Value("${kitchen.task-execution.adaptive-estimation.max-estimate-seconds:7200}")
            long maxEstimateSeconds
    ) {

        validateConfiguration(
                learningRate,
                maxErrorSeconds,
                minEstimateSeconds,
                maxEstimateSeconds
        );

        this.foodItems = Objects.requireNonNull(foodItems);

        this.estimates = Objects.requireNonNull(estimates);

        this.fallbackService =
                Objects.requireNonNull(fallbackService);

        this.taskExecutionEnabled = taskExecutionEnabled;

        this.adaptiveEstimationEnabled =
                adaptiveEstimationEnabled;

        this.learningRate = learningRate;

        this.maxErrorSeconds =
                BigDecimal.valueOf(maxErrorSeconds);

        this.minEstimateSeconds =
                BigDecimal.valueOf(minEstimateSeconds);

        this.maxEstimateSeconds =
                BigDecimal.valueOf(maxEstimateSeconds);
    }

    public boolean isEnabled() {

        return taskExecutionEnabled
                && adaptiveEstimationEnabled;
    }

    /**
     * Must be invoked inside the task completion transaction,
     * after the parent order has been locked.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void learnFromCompletedExecution(
            KitchenTaskExecution execution
    ) {

        if (!isEnabled()
                || execution == null
                || !execution.isHistoricalSample()
                || execution.getAdaptiveEstimateAppliedAt() != null) {

            return;
        }

        Long foodItemId = Objects.requireNonNull(
                execution.getFoodItem().getId(),
                "Completed execution must reference a persisted food item"
        );

        /*
         * Lock the food item before accessing the estimate.
         *
         * This prevents concurrent creation of duplicate
         * food-item/resource estimate rows.
         */
        FoodItem foodItem = foodItems
                .findByIdForUpdate(foodItemId)
                .orElseThrow(() -> new IllegalStateException(
                        "Food item not found for completed execution"
                ));

        FoodItemResourceEstimate estimate =
                estimates.findByFoodItem_IdAndResourceForUpdate(
                        foodItemId,
                        execution.getResource()
                ).orElse(null);

        long oldEstimateSeconds = estimate == null
                ? fallbackService.fallbackSeconds(foodItem)
                : estimate.getPreparationEstimateSeconds();

        long newEstimateSeconds = calculateNewEstimate(
                oldEstimateSeconds,
                execution.getActualDurationSeconds(),
                execution.getPredictedDurationSeconds(),
                execution.getQuantity()
        );

        LocalDateTime appliedAt = LocalDateTime
                .now(ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.MICROS);

        if (appliedAt.isBefore(execution.getCompletedAt())) {

            appliedAt = execution.getCompletedAt();
        }

        if (estimate == null) {

            estimates.save(
                    new FoodItemResourceEstimate(
                            foodItem,
                            execution.getResource(),
                            newEstimateSeconds,
                            appliedAt
                    )
            );

        } else {

            /*
             * Preserve chronological consistency even if
             * executions complete in a different order.
             */
            if (appliedAt.isBefore(estimate.getUpdatedAt())) {

                appliedAt = estimate.getUpdatedAt();
            }

            estimate.updatePreparationEstimateSeconds(
                    newEstimateSeconds,
                    appliedAt
            );
        }

        /*
         * Record learning even when rounding or clamping
         * leaves the numerical estimate unchanged.
         */
        execution.markAdaptiveEstimateApplied(appliedAt);
    }

    long calculateNewEstimate(
            long oldEstimateSeconds,
            Long actualDurationSeconds,
            long predictedDurationSeconds,
            int quantity
    ) {

        if (oldEstimateSeconds < 0
                || actualDurationSeconds == null
                || actualDurationSeconds <= 0
                || predictedDurationSeconds < 0
                || quantity <= 0) {

            throw new IllegalArgumentException(
                    "Invalid preparation observation"
            );
        }

        BigDecimal quantityValue =
                BigDecimal.valueOf(quantity);

        /*
         * Work with quantity-scaled values so no division
         * or rounding is required until the final result.
         */
        BigDecimal totalError =
                BigDecimal.valueOf(actualDurationSeconds)
                        .subtract(
                                BigDecimal.valueOf(
                                        predictedDurationSeconds
                                )
                        );

        BigDecimal scaledErrorLimit =
                maxErrorSeconds.multiply(quantityValue);

        BigDecimal boundedTotalError = clamp(
                totalError,
                scaledErrorLimit.negate(),
                scaledErrorLimit
        );

        BigDecimal scaledCandidate =
                BigDecimal.valueOf(oldEstimateSeconds)
                        .multiply(quantityValue)
                        .add(
                                learningRate.multiply(
                                        boundedTotalError
                                )
                        );

        BigDecimal boundedScaledCandidate = clamp(
                scaledCandidate,
                minEstimateSeconds.multiply(quantityValue),
                maxEstimateSeconds.multiply(quantityValue)
        );

        /*
         * Convert the quantity-scaled estimate to seconds
         * per item and round exactly once.
         */
        return boundedScaledCandidate
                .divide(
                        quantityValue,
                        0,
                        RoundingMode.HALF_UP
                )
                .longValueExact();
    }

    private static BigDecimal clamp(
            BigDecimal value,
            BigDecimal minimum,
            BigDecimal maximum
    ) {

        return value.max(minimum).min(maximum);
    }

    private static void validateConfiguration(
            BigDecimal learningRate,
            long maxErrorSeconds,
            long minEstimateSeconds,
            long maxEstimateSeconds
    ) {

        if (learningRate == null
                || learningRate.compareTo(BigDecimal.ZERO) <= 0
                || learningRate.compareTo(BigDecimal.ONE) > 0) {

            throw new IllegalArgumentException(
                    "Learning rate must be greater than zero "
                            + "and at most one"
            );
        }

        if (maxErrorSeconds <= 0) {

            throw new IllegalArgumentException(
                    "Maximum prediction error must be positive"
            );
        }

        if (minEstimateSeconds <= 0) {

            throw new IllegalArgumentException(
                    "Minimum estimate must be positive"
            );
        }

        if (maxEstimateSeconds < minEstimateSeconds) {

            throw new IllegalArgumentException(
                    "Maximum estimate must not be below "
                            + "the minimum estimate"
            );
        }
    }
}