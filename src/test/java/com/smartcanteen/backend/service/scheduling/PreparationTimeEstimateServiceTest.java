package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.FoodItemResourceEstimate;
import com.smartcanteen.backend.repository.FoodItemResourceEstimateRepository;

import org.junit.jupiter.api.Test;

import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static com.smartcanteen.backend.entity.KitchenResourceType.FRYER;
import static com.smartcanteen.backend.entity.KitchenResourceType.GRILL;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PreparationTimeEstimateServiceTest {

    private final FoodItemResourceEstimateRepository repository =
            mock(FoodItemResourceEstimateRepository.class);

    private final PreparationTimeEstimateService service =
            new PreparationTimeEstimateService(repository);


    @Test
    void returnsResourceSpecificEstimateWhenAvailable() {

        FoodItem food = createFood(9L, 7);

        FoodItemResourceEstimate estimate =
                new FoodItemResourceEstimate(
                        food,
                        GRILL,
                        317L,
                        LocalDateTime.now(ZoneOffset.UTC)
                );

        when(repository.findByFoodItem_IdAndResource(
                9L,
                GRILL
        )).thenReturn(Optional.of(estimate));

        assertEquals(
                317L,
                service.estimateSeconds(food, GRILL)
        );

        verify(repository)
                .findByFoodItem_IdAndResource(9L, GRILL);

        verifyNoMoreInteractions(repository);
    }


    @Test
    void fallsBackToOriginalPreparationTimeInSeconds() {

        FoodItem food = createFood(9L, 7);

        when(repository.findByFoodItem_IdAndResource(
                9L,
                GRILL
        )).thenReturn(Optional.empty());

        assertEquals(
                420L,
                service.estimateSeconds(food, GRILL)
        );

        verify(repository)
                .findByFoodItem_IdAndResource(9L, GRILL);

        verifyNoMoreInteractions(repository);
    }


    @Test
    void isolatesEstimatesByKitchenResource() {

        FoodItem food = createFood(9L, 7);

        when(repository.findByFoodItem_IdAndResource(
                9L,
                GRILL
        )).thenReturn(
                Optional.of(
                        new FoodItemResourceEstimate(
                                food,
                                GRILL,
                                317L,
                                LocalDateTime.now(ZoneOffset.UTC)
                        )
                )
        );

        when(repository.findByFoodItem_IdAndResource(
                9L,
                FRYER
        )).thenReturn(Optional.empty());

        assertEquals(
                317L,
                service.estimateSeconds(food, GRILL)
        );

        assertEquals(
                420L,
                service.estimateSeconds(food, FRYER)
        );

        verify(repository)
                .findByFoodItem_IdAndResource(9L, GRILL);

        verify(repository)
                .findByFoodItem_IdAndResource(9L, FRYER);

        verifyNoMoreInteractions(repository);
    }


    @Test
    void preservesZeroMinutePreparationEstimate() {

        FoodItem food = createFood(9L, 0);

        when(repository.findByFoodItem_IdAndResource(
                9L,
                GRILL
        )).thenReturn(Optional.empty());

        assertEquals(
                0L,
                service.estimateSeconds(food, GRILL)
        );

        verify(repository)
                .findByFoodItem_IdAndResource(9L, GRILL);

        verifyNoMoreInteractions(repository);
    }


    @Test
    void rejectsNegativeResourceEstimate() {

        FoodItem food = createFood(9L, 7);

        assertThrows(
                IllegalArgumentException.class,
                () -> new FoodItemResourceEstimate(
                        food,
                        GRILL,
                        -1L,
                        LocalDateTime.now(ZoneOffset.UTC)
                )
        );

        verifyNoInteractions(repository);
    }


    private FoodItem createFood(
            Long id,
            int preparationMinutes
    ) {

        FoodItem food = new FoodItem();

        ReflectionTestUtils.setField(food, "id", id);

        food.setPrepTimeMinutes(preparationMinutes);

        return food;
    }
}