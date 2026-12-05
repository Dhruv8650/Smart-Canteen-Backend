package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.entity.*;
import com.smartcanteen.backend.repository.FoodItemRepository;
import com.smartcanteen.backend.repository.FoodItemResourceEstimateRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

import static com.smartcanteen.backend.entity.KitchenResourceType.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AdaptivePreparationTimeEstimatorServiceTest {

    private static final LocalDateTime BASE =
            LocalDateTime.of(2026, 1, 1, 8, 0);

    private final FoodItemRepository foodItems =
            mock(FoodItemRepository.class);

    private final FoodItemResourceEstimateRepository estimates =
            mock(FoodItemResourceEstimateRepository.class);

    private final PreparationTimeEstimateService fallback =
            mock(PreparationTimeEstimateService.class);

    @Test
    void normalizesQuantityAndRoundsOnlyTheFinalEstimate() {

        AdaptivePreparationTimeEstimatorService service =
                service(new BigDecimal("0.25"), 300, 1, 7200);

        assertEquals(
                608L,
                service.calculateNewEstimate(600, 260L, 200, 2)
        );
    }

    @Test
    void preservesFractionalPredictionErrorsUntilFinalRounding() {

        AdaptivePreparationTimeEstimatorService service =
                service(new BigDecimal("0.25"), 300, 1, 7200);

        assertEquals(
                101L,
                service.calculateNewEstimate(100, 110L, 100, 4)
        );
    }

    @Test
    void appliesPositiveAndNegativeBoundedErrors() {

        AdaptivePreparationTimeEstimatorService service =
                service(new BigDecimal("0.25"), 300, 1, 7200);

        assertEquals(
                175L,
                service.calculateNewEstimate(100, 1000L, 0, 1)
        );

        assertEquals(
                25L,
                service.calculateNewEstimate(100, 1L, 1000, 1)
        );
    }

    @Test
    void clampsToConfiguredMinimumAndMaximum() {

        AdaptivePreparationTimeEstimatorService service =
                service(new BigDecimal("0.25"), 300, 1, 7200);

        assertEquals(
                1L,
                service.calculateNewEstimate(1, 1L, 1000, 1)
        );

        assertEquals(
                7200L,
                service.calculateNewEstimate(7200, 1000L, 1, 1)
        );
    }

    @Test
    void protectsLongAndQuantityArithmeticFromOverflow() {

        AdaptivePreparationTimeEstimatorService service =
                service(
                        new BigDecimal("0.25"),
                        Long.MAX_VALUE,
                        1,
                        Long.MAX_VALUE
                );

        assertEquals(
                Long.MAX_VALUE,
                service.calculateNewEstimate(
                        Long.MAX_VALUE,
                        Long.MAX_VALUE,
                        0,
                        Integer.MAX_VALUE
                )
        );
    }

    @Test
    void initializesMissingEstimateFromTheExistingFallback() {

        FoodItem food = food(1L, 5);

        KitchenTaskExecution execution =
                completed(food, 2, 300, 360, GRILL);

        when(foodItems.findByIdForUpdate(1L))
                .thenReturn(Optional.of(food));

        when(estimates.findByFoodItem_IdAndResourceForUpdate(1L, GRILL))
                .thenReturn(Optional.empty());

        when(fallback.fallbackSeconds(food))
                .thenReturn(300L);

        when(estimates.save(any(FoodItemResourceEstimate.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AdaptivePreparationTimeEstimatorService service =
                service(new BigDecimal("0.25"), 300, 1, 7200);

        service.learnFromCompletedExecution(execution);

        var saved = org.mockito.ArgumentCaptor
                .forClass(FoodItemResourceEstimate.class);

        verify(estimates).save(saved.capture());

        assertEquals(
                308L,
                saved.getValue().getPreparationEstimateSeconds()
        );

        assertNotNull(execution.getAdaptiveEstimateAppliedAt());
    }

    @Test
    void keepsFoodItemAndResourceEstimatesIndependent() {

        FoodItem firstFood = food(1L, 5);
        FoodItem secondFood = food(2L, 5);

        FoodItemResourceEstimate grillEstimate =
                new FoodItemResourceEstimate(
                        firstFood, GRILL, 300, BASE
                );

        FoodItemResourceEstimate fryerEstimate =
                new FoodItemResourceEstimate(
                        firstFood, FRYER, 400, BASE
                );

        FoodItemResourceEstimate secondFoodEstimate =
                new FoodItemResourceEstimate(
                        secondFood, GRILL, 500, BASE
                );

        when(foodItems.findByIdForUpdate(1L))
                .thenReturn(Optional.of(firstFood));

        when(foodItems.findByIdForUpdate(2L))
                .thenReturn(Optional.of(secondFood));

        when(estimates.findByFoodItem_IdAndResourceForUpdate(1L, GRILL))
                .thenReturn(Optional.of(grillEstimate));

        when(estimates.findByFoodItem_IdAndResourceForUpdate(1L, FRYER))
                .thenReturn(Optional.of(fryerEstimate));

        when(estimates.findByFoodItem_IdAndResourceForUpdate(2L, GRILL))
                .thenReturn(Optional.of(secondFoodEstimate));

        AdaptivePreparationTimeEstimatorService service =
                service(new BigDecimal("0.25"), 300, 1, 7200);

        service.learnFromCompletedExecution(
                completed(firstFood, 1, 300, 360, GRILL)
        );

        assertEquals(315L, grillEstimate.getPreparationEstimateSeconds());
        assertEquals(400L, fryerEstimate.getPreparationEstimateSeconds());
        assertEquals(500L, secondFoodEstimate.getPreparationEstimateSeconds());

        service.learnFromCompletedExecution(
                completed(firstFood, 1, 400, 360, FRYER)
        );

        service.learnFromCompletedExecution(
                completed(secondFood, 1, 500, 580, GRILL)
        );

        assertEquals(315L, grillEstimate.getPreparationEstimateSeconds());
        assertEquals(390L, fryerEstimate.getPreparationEstimateSeconds());
        assertEquals(520L, secondFoodEstimate.getPreparationEstimateSeconds());

        verifyNoInteractions(fallback);

        verify(estimates, never()).save(any(FoodItemResourceEstimate.class));
    }

    @Test
    void preventsDuplicateLearningFromTheSameExecution() {

        FoodItem food = food(1L, 5);

        KitchenTaskExecution execution =
                completed(food, 1, 300, 360, GRILL);

        when(foodItems.findByIdForUpdate(1L))
                .thenReturn(Optional.of(food));

        when(estimates.findByFoodItem_IdAndResourceForUpdate(1L, GRILL))
                .thenReturn(Optional.empty());

        when(fallback.fallbackSeconds(food))
                .thenReturn(300L);

        when(estimates.save(any(FoodItemResourceEstimate.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AdaptivePreparationTimeEstimatorService service =
                service(new BigDecimal("0.25"), 300, 1, 7200);

        service.learnFromCompletedExecution(execution);

        service.learnFromCompletedExecution(execution);

        verify(estimates, times(1)).save(any());

        verify(estimates, times(1))
                .findByFoodItem_IdAndResourceForUpdate(1L, GRILL);

        assertNotNull(execution.getAdaptiveEstimateAppliedAt());
    }

    @Test
    void recordsAppliedMarkerWhenRoundingLeavesEstimateUnchanged() {

        FoodItem food = food(1L, 5);

        KitchenTaskExecution execution =
                completed(food, 1, 300, 301, GRILL);

        FoodItemResourceEstimate estimate =
                new FoodItemResourceEstimate(food, GRILL, 300, BASE);

        when(foodItems.findByIdForUpdate(1L))
                .thenReturn(Optional.of(food));

        when(estimates.findByFoodItem_IdAndResourceForUpdate(1L, GRILL))
                .thenReturn(Optional.of(estimate));

        AdaptivePreparationTimeEstimatorService service =
                service(new BigDecimal("0.25"), 300, 1, 7200);

        service.learnFromCompletedExecution(execution);

        assertEquals(300L, estimate.getPreparationEstimateSeconds());

        assertNotNull(execution.getAdaptiveEstimateAppliedAt());
    }

    @Test
    void ignoresInvalidIncompleteAbandonedAndZeroDurationExecutions() {

        FoodItem food = food(1L, 5);

        KitchenTaskExecution incomplete =
                new KitchenTaskExecution(
                        item(food, 1), GRILL, 1, 300, BASE
                );

        KitchenTaskExecution abandoned =
                new KitchenTaskExecution(
                        item(food, 1), GRILL, 1, 300, BASE
                );

        abandoned.abandon(BASE.plusSeconds(1));

        KitchenTaskExecution zeroDuration =
                new KitchenTaskExecution(
                        item(food, 1), GRILL, 1, 300, BASE
                );

        zeroDuration.start(BASE);
        zeroDuration.complete(BASE);

        AdaptivePreparationTimeEstimatorService service =
                service(new BigDecimal("0.25"), 300, 1, 7200);

        service.learnFromCompletedExecution(null);
        service.learnFromCompletedExecution(incomplete);
        service.learnFromCompletedExecution(abandoned);
        service.learnFromCompletedExecution(zeroDuration);

        verifyNoInteractions(foodItems, estimates, fallback);

        assertNull(incomplete.getAdaptiveEstimateAppliedAt());
        assertNull(abandoned.getAdaptiveEstimateAppliedAt());
        assertNull(zeroDuration.getAdaptiveEstimateAppliedAt());
    }

    @Test
    void requiresBothFeatureFlags() {

        FoodItem food = food(1L, 5);

        KitchenTaskExecution execution =
                completed(food, 1, 300, 360, GRILL);

        AdaptivePreparationTimeEstimatorService taskDisabled =
                service(
                        new BigDecimal("0.25"),
                        300,
                        1,
                        7200,
                        false,
                        true
                );

        AdaptivePreparationTimeEstimatorService adaptiveDisabled =
                service(
                        new BigDecimal("0.25"),
                        300,
                        1,
                        7200,
                        true,
                        false
                );

        assertFalse(taskDisabled.isEnabled());
        assertFalse(adaptiveDisabled.isEnabled());

        taskDisabled.learnFromCompletedExecution(execution);

        adaptiveDisabled.learnFromCompletedExecution(execution);

        verifyNoInteractions(foodItems, estimates, fallback);
    }

    @Test
    void rejectsInvalidConfigurationAndMathematicalInputs() {

        assertThrows(
                IllegalArgumentException.class,
                () -> service(null, 300, 1, 7200)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> service(BigDecimal.ZERO, 300, 1, 7200)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> service(new BigDecimal("1.01"), 300, 1, 7200)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> service(new BigDecimal("0.25"), 0, 1, 7200)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> service(new BigDecimal("0.25"), 300, 0, 7200)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> service(new BigDecimal("0.25"), 300, 10, 9)
        );

        AdaptivePreparationTimeEstimatorService valid =
                service(new BigDecimal("0.25"), 300, 1, 7200);

        assertThrows(
                IllegalArgumentException.class,
                () -> valid.calculateNewEstimate(-1, 10L, 10, 1)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> valid.calculateNewEstimate(1, null, 10, 1)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> valid.calculateNewEstimate(1, 0L, 10, 1)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> valid.calculateNewEstimate(1, 10L, -1, 1)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> valid.calculateNewEstimate(1, 10L, 10, 0)
        );
    }

    private AdaptivePreparationTimeEstimatorService service(
            BigDecimal learningRate,
            long maxError,
            long minEstimate,
            long maxEstimate
    ) {
        return service(
                learningRate,
                maxError,
                minEstimate,
                maxEstimate,
                true,
                true
        );
    }

    private AdaptivePreparationTimeEstimatorService service(
            BigDecimal learningRate,
            long maxError,
            long minEstimate,
            long maxEstimate,
            boolean taskEnabled,
            boolean adaptiveEnabled
    ) {
        return new AdaptivePreparationTimeEstimatorService(
                foodItems,
                estimates,
                fallback,
                taskEnabled,
                adaptiveEnabled,
                learningRate,
                maxError,
                minEstimate,
                maxEstimate
        );
    }

    private static FoodItem food(long id, int prepMinutes) {

        FoodItem food = new FoodItem();

        ReflectionTestUtils.setField(food, "id", id);

        food.setName("Test food");
        food.setCategory(FoodCategory.MAIN);
        food.setPrice(BigDecimal.ONE);
        food.setItemType(ItemType.COOKED);
        food.setPrepTimeMinutes(prepMinutes);

        return food;
    }

    private static OrderItem item(FoodItem food, int quantity) {

        OrderItem item = new OrderItem();

        ReflectionTestUtils.setField(
                item,
                "id",
                System.nanoTime()
        );

        item.setFoodItem(food);
        item.setQuantity(quantity);

        return item;
    }

    private static KitchenTaskExecution completed(
            FoodItem food,
            int quantity,
            long predicted,
            long actual,
            KitchenResourceType resource
    ) {

        KitchenTaskExecution execution =
                new KitchenTaskExecution(
                        item(food, quantity),
                        resource,
                        1,
                        predicted,
                        BASE
                );

        execution.start(BASE.plusSeconds(1));

        execution.complete(BASE.plusSeconds(1 + actual));

        return execution;
    }
}