package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.FoodItemResourceEstimate;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.repository.FoodItemResourceEstimateRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

@Service
@RequiredArgsConstructor
public class PreparationTimeEstimateService {

    private final FoodItemResourceEstimateRepository estimates;


    @Transactional(readOnly = true)
    public long estimateSeconds(
            FoodItem foodItem,
            KitchenResourceType resource
    ) {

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
}