package com.smartcanteen.backend.repository;

import com.smartcanteen.backend.entity.FoodItemResourceEstimate;
import com.smartcanteen.backend.entity.KitchenResourceType;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface FoodItemResourceEstimateRepository
        extends JpaRepository<FoodItemResourceEstimate, Long> {


    Optional<FoodItemResourceEstimate>
    findByFoodItem_IdAndResource(
            Long foodItemId,
            KitchenResourceType resource
    );
}