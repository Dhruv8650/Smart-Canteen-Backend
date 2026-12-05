package com.smartcanteen.backend.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Check;

import java.time.LocalDateTime;
import java.util.Objects;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(
        name = "food_item_resource_estimates",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_food_item_resource_estimate",
                columnNames = {
                        "food_item_id",
                        "resource"
                }
        )
)
@Check(constraints = "preparation_estimate_seconds >= 0")
public class FoodItemResourceEstimate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(
            fetch = FetchType.LAZY,
            optional = false
    )
    @JoinColumn(
            name = "food_item_id",
            nullable = false,
            updatable = false
    )
    private FoodItem foodItem;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private KitchenResourceType resource;

    @Column(
            name = "preparation_estimate_seconds",
            nullable = false
    )
    private long preparationEstimateSeconds;

    @Column(nullable = false)
    private LocalDateTime updatedAt;

    @Version
    @Column(nullable = false)
    private Long version;


    public FoodItemResourceEstimate(
            FoodItem foodItem,
            KitchenResourceType resource,
            long preparationEstimateSeconds,
            LocalDateTime updatedAt
    ) {

        if (preparationEstimateSeconds < 0) {

            throw new IllegalArgumentException(
                    "Preparation estimate cannot be negative"
            );
        }

        this.foodItem = Objects.requireNonNull(foodItem);

        this.resource = Objects.requireNonNull(resource);

        this.preparationEstimateSeconds =
                preparationEstimateSeconds;

        this.updatedAt = Objects.requireNonNull(updatedAt);
    }
    public void updatePreparationEstimateSeconds(
            long preparationEstimateSeconds,
            LocalDateTime updatedAt
    ) {

        if (preparationEstimateSeconds < 0) {

            throw new IllegalArgumentException(
                    "Preparation estimate cannot be negative"
            );
        }

        Objects.requireNonNull(
                updatedAt,
                "Estimate update timestamp cannot be null"
        );

        if (updatedAt.isBefore(this.updatedAt)) {

            throw new IllegalArgumentException(
                    "Estimate update timestamp cannot move backwards"
            );
        }

        this.preparationEstimateSeconds =
                preparationEstimateSeconds;

        this.updatedAt = updatedAt;
    }
}