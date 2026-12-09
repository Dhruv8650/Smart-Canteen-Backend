package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.entity.FoodItem;
import com.smartcanteen.backend.entity.FoodItemResourceEstimate;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.repository.FoodItemRepository;
import com.smartcanteen.backend.repository.FoodItemResourceEstimateRepository;
import com.smartcanteen.backend.service.scheduling.AdaptivePreparationTimeEstimatorService;
import com.smartcanteen.backend.service.scheduling.PreparationTimeEstimateService;
import org.mockito.invocation.InvocationOnMock;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Stateful test repositories used by the real production estimate services.
 * They preserve lookup, creation, update and replay semantics while excluding
 * database locking and transaction latency from fast experimental runs.
 */
public final class ExperimentalEstimateState {

    private final Map<Long, FoodItem> foodItems = new HashMap<>();
    private final Map<EstimateKey, FoodItemResourceEstimate> estimates =
            new HashMap<>();
    private final FoodItemRepository foodItemRepository = mock(
            FoodItemRepository.class
    );
    private final FoodItemResourceEstimateRepository estimateRepository =
            mock(FoodItemResourceEstimateRepository.class);
    private final PreparationTimeEstimateService estimateService;
    private final AdaptivePreparationTimeEstimatorService adaptiveEstimator;

    public ExperimentalEstimateState(boolean adaptiveEnabled) {
        configureRepositories();
        estimateService = new PreparationTimeEstimateService(
                estimateRepository
        );
        adaptiveEstimator = new AdaptivePreparationTimeEstimatorService(
                foodItemRepository,
                estimateRepository,
                estimateService,
                true,
                adaptiveEnabled,
                BigDecimal.valueOf(0.25),
                300L,
                1L,
                7200L
        );
    }

    public void register(FoodItem foodItem) {
        if (foodItem == null || foodItem.getId() == null) {
            throw new IllegalArgumentException("A persisted food item is required");
        }
        foodItems.put(foodItem.getId(), foodItem);
    }

    public PreparationTimeEstimateService estimateService() {
        return estimateService;
    }

    public AdaptivePreparationTimeEstimatorService adaptiveEstimator() {
        return adaptiveEstimator;
    }

    public OptionalLong estimateSeconds(
            Long foodItemId,
            KitchenResourceType resource
    ) {
        FoodItemResourceEstimate estimate = estimates.get(
                new EstimateKey(foodItemId, resource)
        );
        return estimate == null
                ? OptionalLong.empty()
                : OptionalLong.of(estimate.getPreparationEstimateSeconds());
    }

    private void configureRepositories() {
        when(foodItemRepository.findByIdForUpdate(anyLong()))
                .thenAnswer(invocation -> Optional.ofNullable(
                        foodItems.get(invocation.getArgument(0, Long.class))
                ));

        when(estimateRepository.findByFoodItem_IdAndResource(
                anyLong(),
                any(KitchenResourceType.class)
        )).thenAnswer(this::findEstimate);

        when(estimateRepository.findByFoodItem_IdAndResourceForUpdate(
                anyLong(),
                any(KitchenResourceType.class)
        )).thenAnswer(this::findEstimate);

        when(estimateRepository.findByFoodItem_IdIn(anyCollection()))
                .thenAnswer(invocation -> {
                    Collection<Long> ids = invocation.getArgument(0);
                    List<FoodItemResourceEstimate> result = new ArrayList<>();
                    for (Map.Entry<EstimateKey, FoodItemResourceEstimate> entry
                            : estimates.entrySet()) {
                        if (ids.contains(entry.getKey().foodItemId())) {
                            result.add(entry.getValue());
                        }
                    }
                    return result;
                });

        doAnswer(invocation -> {
            FoodItemResourceEstimate estimate = invocation.getArgument(0);
            estimates.put(
                    new EstimateKey(
                            estimate.getFoodItem().getId(),
                            estimate.getResource()
                    ),
                    estimate
            );
            return estimate;
        }).when(estimateRepository).save(any(FoodItemResourceEstimate.class));
    }

    private Optional<FoodItemResourceEstimate> findEstimate(
            InvocationOnMock invocation
    ) {
        Long foodItemId = invocation.getArgument(0, Long.class);
        KitchenResourceType resource = invocation.getArgument(
                1,
                KitchenResourceType.class
        );
        return Optional.ofNullable(
                estimates.get(new EstimateKey(foodItemId, resource))
        );
    }

    private record EstimateKey(
            Long foodItemId,
            KitchenResourceType resource
    ) {
    }
}
