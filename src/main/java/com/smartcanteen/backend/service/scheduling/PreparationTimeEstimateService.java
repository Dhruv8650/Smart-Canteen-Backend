package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.FoodItemResourceEstimate;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.repository.FoodItemResourceEstimateRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.function.ToLongFunction;

@Service
@RequiredArgsConstructor
public class PreparationTimeEstimateService {

    private final FoodItemResourceEstimateRepository estimates;


    @Transactional(readOnly = true)
    public long estimateSeconds(
            FoodItem foodItem,
            KitchenResourceType resource
    ) {

        Objects.requireNonNull(
                foodItem,
                "Food item cannot be null"
        );

        Objects.requireNonNull(
                resource,
                "Kitchen resource cannot be null"
        );

        return estimates.findByFoodItem_IdAndResource(
                        foodItem.getId(),
                        resource
                )

                .map(
                        FoodItemResourceEstimate
                                ::getPreparationEstimateSeconds
                )

                .orElseGet(
                        () -> fallbackSeconds(foodItem)
                );
    }

    @Transactional(readOnly = true)
    public EstimateContext loadContext(
            Collection<FoodItem> foodItems
    ) {

        if (foodItems == null || foodItems.isEmpty()) {
            return new EstimateContext(
                    Map.of(),
                    this::fallbackSeconds
            );
        }

        LinkedHashSet<Long> ids = new LinkedHashSet<>();

        for (FoodItem foodItem : foodItems) {
            if (foodItem != null && foodItem.getId() != null) {
                ids.add(foodItem.getId());
            }
        }

        if (ids.isEmpty()) {
            return new EstimateContext(
                    Map.of(),
                    this::fallbackSeconds
            );
        }

        Map<EstimateKey, Long> values = new HashMap<>();

        for (FoodItemResourceEstimate estimate :
                estimates.findByFoodItem_IdIn(ids)) {

            if (estimate == null
                    || estimate.getFoodItem() == null
                    || estimate.getFoodItem().getId() == null
                    || estimate.getResource() == null) {
                continue;
            }

            long estimateSeconds =
                    estimate.getPreparationEstimateSeconds();

            if (estimateSeconds < 0) {
                throw new IllegalStateException(
                        "Stored preparation estimate cannot be negative"
                );
            }

            values.put(
                    new EstimateKey(
                            estimate.getFoodItem().getId(),
                            estimate.getResource()
                    ),
                    estimateSeconds
            );
        }

        return new EstimateContext(
                Map.copyOf(values),
                this::fallbackSeconds
        );
    }

    public long fallbackSeconds(FoodItem foodItem) {

        Objects.requireNonNull(
                foodItem,
                "Food item cannot be null"
        );

        long preparationMinutes =
                foodItem.getPrepTimeMinutes();

        if (preparationMinutes < 0) {

            throw new IllegalArgumentException(
                    "Preparation time cannot be negative"
            );
        }

        return Math.multiplyExact(
                preparationMinutes,
                60L
        );
    }

    private record EstimateKey(
            Long foodItemId,
            KitchenResourceType resource
    ) {
    }

    public static final class EstimateContext {

        private final Map<EstimateKey, Long> values;
        private final ToLongFunction<FoodItem> fallback;

        private EstimateContext(
                Map<EstimateKey, Long> values,
                ToLongFunction<FoodItem> fallback
        ) {
            this.values = values;
            this.fallback = fallback;
        }

        public long estimateSeconds(
                FoodItem foodItem,
                KitchenResourceType resource
        ) {
            Objects.requireNonNull(
                    foodItem,
                    "Food item cannot be null"
            );

            Objects.requireNonNull(
                    resource,
                    "Kitchen resource cannot be null"
            );

            Long learned = foodItem.getId() == null
                    ? null
                    : values.get(
                    new EstimateKey(
                            foodItem.getId(),
                            resource
                    )
            );

            return learned == null
                    ? fallback.applyAsLong(foodItem)
                    : learned;
        }
    }
}
