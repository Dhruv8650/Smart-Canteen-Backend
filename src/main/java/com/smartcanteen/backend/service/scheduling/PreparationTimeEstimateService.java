package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.FoodItemResourceEstimate;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.repository.FoodItemResourceEstimateRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
                        () -> foodItem.getPrepTimeMinutes() * 60L
                );
    }
}