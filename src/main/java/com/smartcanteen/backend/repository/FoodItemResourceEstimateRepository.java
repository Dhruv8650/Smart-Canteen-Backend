package com.smartcanteen.backend.repository;

import com.smartcanteen.backend.entity.FoodItemResourceEstimate;
import com.smartcanteen.backend.entity.KitchenResourceType;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;


public interface FoodItemResourceEstimateRepository
        extends JpaRepository<FoodItemResourceEstimate, Long> {


    Optional<FoodItemResourceEstimate>
    findByFoodItem_IdAndResource(
            Long foodItemId,
            KitchenResourceType resource
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        select estimate
        from FoodItemResourceEstimate estimate
        where estimate.foodItem.id = :foodItemId
          and estimate.resource = :resource
        """)
    Optional<FoodItemResourceEstimate>
    findByFoodItem_IdAndResourceForUpdate(
            @Param("foodItemId") Long foodItemId,
            @Param("resource") KitchenResourceType resource
    );
}