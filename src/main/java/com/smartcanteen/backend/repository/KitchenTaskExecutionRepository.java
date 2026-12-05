package com.smartcanteen.backend.repository;

import com.smartcanteen.backend.entity.KitchenTaskExecution;
import com.smartcanteen.backend.entity.TaskExecutionStatus;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface KitchenTaskExecutionRepository
        extends JpaRepository<KitchenTaskExecution, Long> {


    Optional<KitchenTaskExecution>
    findFirstByOrderItem_IdOrderByScheduleGenerationDesc(
            Long orderItemId
    );


    Optional<KitchenTaskExecution>
    findByOrderItem_IdAndScheduleGeneration(
            Long orderItemId,
            long scheduleGeneration
    );


    Optional<KitchenTaskExecution>
    findByIdAndOrderItem_Id(
            Long executionId,
            Long orderItemId
    );


    List<KitchenTaskExecution>
    findByOrderItem_Order_IdAndStatusIn(
            Long orderId,
            Collection<TaskExecutionStatus> statuses
    );


    @Query("""
            select execution
            from KitchenTaskExecution execution
            join fetch execution.orderItem item
            join fetch item.order parentOrder
            where item.id in :itemIds
              and execution.scheduleGeneration = (
                  select max(attempt.scheduleGeneration)
                  from KitchenTaskExecution attempt
                  where attempt.orderItem = execution.orderItem
              )
            order by parentOrder.id, item.id
            """)
    List<KitchenTaskExecution> findLatestForItems(
            @Param("itemIds") Collection<Long> itemIds
    );
}
