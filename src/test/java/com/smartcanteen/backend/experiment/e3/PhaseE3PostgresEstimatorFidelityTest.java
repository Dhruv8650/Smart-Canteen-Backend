package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.entity.FoodCategory;
import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.ItemType;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.KitchenTaskExecution;
import com.smartcanteen.backend.entity.OrderItem;
import com.smartcanteen.backend.repository.FoodItemRepository;
import com.smartcanteen.backend.repository.FoodItemResourceEstimateRepository;
import com.smartcanteen.backend.service.scheduling.AdaptivePreparationTimeEstimatorService;
import com.smartcanteen.backend.service.scheduling.PreparationTimeEstimateService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * PostgreSQL fidelity check for the real estimator and execution lifecycle.
 * The test is intentionally opt-in through the Testcontainers JDBC URL.
 */
@DataJpaTest(properties = {
        "kitchen.task-execution.enabled=true",
        "kitchen.task-execution.adaptive-estimation.enabled=true",
        "kitchen.task-execution.adaptive-estimation.learning-rate=0.25",
        "kitchen.task-execution.adaptive-estimation.max-error-seconds=300",
        "kitchen.task-execution.adaptive-estimation.min-estimate-seconds=1",
        "kitchen.task-execution.adaptive-estimation.max-estimate-seconds=7200",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.datasource.url=jdbc:tc:postgresql:16-alpine:///phasee3",
        "spring.datasource.username=test",
        "spring.datasource.password=test",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.sql.init.mode=never"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({
        PreparationTimeEstimateService.class,
        AdaptivePreparationTimeEstimatorService.class
})
class PhaseE3PostgresEstimatorFidelityTest {

    private static final LocalDateTime EPOCH =
            LocalDateTime.of(2026, 1, 1, 0, 0);

    @Autowired
    private FoodItemRepository foodItems;

    @Autowired
    private FoodItemResourceEstimateRepository estimates;

    @Autowired
    private AdaptivePreparationTimeEstimatorService estimator;

    @Test
    void postgresEstimateMatchesStatefulDoubleAcrossLearningAndReplay()
            {
        FoodItem foodItem = foodItem("E3-POSTGRES-GRILL", 5);
        foodItem = foodItems.saveAndFlush(foodItem);
        ExperimentalEstimateState state = new ExperimentalEstimateState(true);
        state.register(foodItem);

        List<Long> predictions = List.of(300L, 240L, 210L, 220L);
        List<Long> actuals = List.of(60L, 120L, 250L, 220L);
        List<Long> expected = List.of(240L, 210L, 220L, 220L);

        for (int index = 0; index < predictions.size(); index++) {
            KitchenTaskExecution persistedExecution = execution(
                    foodItem,
                    1,
                    predictions.get(index),
                    actuals.get(index),
                    index * 1_000L
            );
            KitchenTaskExecution doubleExecution = execution(
                    foodItem,
                    1,
                    predictions.get(index),
                    actuals.get(index),
                    index * 1_000L
            );
            estimator.learnFromCompletedExecution(persistedExecution);
            state.adaptiveEstimator().learnFromCompletedExecution(
                    doubleExecution
            );

            long persisted = estimates
                    .findByFoodItem_IdAndResource(
                            foodItem.getId(), KitchenResourceType.GRILL
                    )
                    .orElseThrow()
                    .getPreparationEstimateSeconds();
            assertEquals(expected.get(index), persisted);
            assertEquals(
                    persisted,
                    state.estimateSeconds(
                            foodItem.getId(), KitchenResourceType.GRILL
                    ).orElseThrow()
            );

            estimator.learnFromCompletedExecution(persistedExecution);
            assertEquals(
                    persisted,
                    estimates.findByFoodItem_IdAndResource(
                                    foodItem.getId(),
                                    KitchenResourceType.GRILL
                            )
                            .orElseThrow()
                            .getPreparationEstimateSeconds()
            );
        }
    }

    @Test
    void postgresAndStatefulDoubleNormalizeQuantity() {
        FoodItem foodItem = foodItem("E3-POSTGRES-FRYER", 5);
        foodItem = foodItems.saveAndFlush(foodItem);
        ExperimentalEstimateState state = new ExperimentalEstimateState(true);
        state.register(foodItem);

        KitchenTaskExecution persistedExecution = execution(
                foodItem, 2, 600L, 240L, 0L
        );
        KitchenTaskExecution doubleExecution = execution(
                foodItem, 2, 600L, 240L, 0L
        );
        estimator.learnFromCompletedExecution(persistedExecution);
        state.adaptiveEstimator().learnFromCompletedExecution(doubleExecution);

        long persisted = estimates.findByFoodItem_IdAndResource(
                        foodItem.getId(), KitchenResourceType.FRYER
                )
                .orElseThrow()
                .getPreparationEstimateSeconds();
        assertEquals(255L, persisted);
        assertEquals(
                persisted,
                state.estimateSeconds(
                        foodItem.getId(), KitchenResourceType.FRYER
                ).orElseThrow()
        );
    }

    private FoodItem foodItem(String name, int preparationMinutes) {
        FoodItem foodItem = new FoodItem();
        foodItem.setName(name);
        foodItem.setCategory(FoodCategory.MAIN);
        foodItem.setPrice(BigDecimal.ONE);
        foodItem.setItemType(ItemType.COOKED);
        foodItem.setPrepTimeMinutes(preparationMinutes);
        foodItem.setRequiredResource(
                name.contains("FRYER")
                        ? KitchenResourceType.FRYER
                        : KitchenResourceType.GRILL
        );
        foodItem.setAvailable(true);
        foodItem.setIsPreparedItem(true);
        return foodItem;
    }

    private KitchenTaskExecution execution(
            FoodItem foodItem,
            int quantity,
            long predictedSeconds,
            long actualSeconds,
            long offsetSeconds
    ) {
        OrderItem orderItem = new OrderItem();
        orderItem.setFoodItem(foodItem);
        orderItem.setQuantity(quantity);
        KitchenResourceType resource = foodItem.getRequiredResource();
        LocalDateTime dispatched = EPOCH.plusSeconds(offsetSeconds);
        KitchenTaskExecution execution = new KitchenTaskExecution(
                orderItem,
                resource,
                1L,
                predictedSeconds,
                dispatched
        );
        execution.start(dispatched);
        execution.complete(dispatched.plusSeconds(actualSeconds));
        return execution;
    }
}
