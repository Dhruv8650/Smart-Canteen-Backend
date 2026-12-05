package com.smartcanteen.backend.service.scheduling.impl;

import com.smartcanteen.backend.dto.scheduling.ResourceBottleneck;
import com.smartcanteen.backend.dto.scheduling.ResourceScheduleSnapshot;
import com.smartcanteen.backend.dto.scheduling.ScheduledResourceTask;
import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.entity.Order;
import com.smartcanteen.backend.entity.TaskExecutionStatus;
import com.smartcanteen.backend.service.scheduling.ResourceAwareSchedulingService;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class ResourceAwareSchedulingServiceImpl
        implements ResourceAwareSchedulingService {

    @Override
    public ResourceScheduleSnapshot buildDispatchSnapshot(
            List<Order> orders,
            Map<Long, List<SchedulingTask>> tasksByOrderId,
            Optional<ResourceBottleneck> bottleneck
    ) {
        Map<KitchenResourceType, List<QueueEntry>> entriesByResource =
                initializeEntries();

        int insertion = 0;

        if (orders != null && tasksByOrderId != null) {
            for (Order order : orders) {
                if (order == null) {
                    continue;
                }

                List<SchedulingTask> tasks =
                        tasksByOrderId.get(order.getId());

                if (tasks == null) {
                    continue;
                }

                for (SchedulingTask task : tasks) {
                    if (!isValidTask(task)) {
                        continue;
                    }

                    long effectiveDuration = task.isOverdueActive()
                            ? 0L
                            : task.durationSeconds();

                    entriesByResource
                            .get(task.requiredResource())
                            .add(
                                    new QueueEntry(
                                            task,
                                            effectiveDuration,
                                            insertion++
                                    )
                            );
                }
            }
        }

        Map<KitchenResourceType, List<ScheduledResourceTask>> queues =
                new EnumMap<>(KitchenResourceType.class);

        for (KitchenResourceType resource : KitchenResourceType.values()) {
            List<QueueEntry> entries = entriesByResource.get(resource);

            if (entries.stream().anyMatch(
                    entry -> entry.task().executionMetadata() != null
            )) {
                entries.sort(executionComparator());
            }

            List<ScheduledResourceTask> scheduledTasks = new ArrayList<>();
            int sequence = 0;

            for (QueueEntry entry : entries) {
                sequence++;
                SchedulingTask task = entry.task();

                scheduledTasks.add(
                        ScheduledResourceTask.fromSeconds(
                                task.orderId(),
                                task.orderItemId(),
                                task.foodItemId(),
                                resource,
                                entry.effectiveDurationSeconds(),
                                sequence,
                                task.executionMetadata(),
                                task.isOverdueActive()
                        )
                );
            }

            queues.put(resource, scheduledTasks);
        }

        return new ResourceScheduleSnapshot(
                queues,
                resolveBottleneckResource(bottleneck),
                countTasks(queues)
        );
    }

    private Map<KitchenResourceType, List<QueueEntry>> initializeEntries() {
        Map<KitchenResourceType, List<QueueEntry>> result =
                new EnumMap<>(KitchenResourceType.class);

        for (KitchenResourceType resource : KitchenResourceType.values()) {
            result.put(resource, new ArrayList<>());
        }

        return result;
    }

    private Comparator<QueueEntry> executionComparator() {
        return (left, right) -> {
            int rankComparison = Integer.compare(
                    executionRank(left.task()),
                    executionRank(right.task())
            );

            if (rankComparison != 0) {
                return rankComparison;
            }

            if (executionRank(left.task()) >= 2) {
                return Integer.compare(
                        left.insertion(),
                        right.insertion()
                );
            }

            LocalDateTime leftTime = executionOrderingTime(left.task());
            LocalDateTime rightTime = executionOrderingTime(right.task());

            int timeComparison = Comparator.nullsLast(
                    Comparator.<LocalDateTime>naturalOrder()
            ).compare(leftTime, rightTime);

            if (timeComparison != 0) {
                return timeComparison;
            }

            int idComparison = Comparator.nullsLast(
                    Comparator.<Long>naturalOrder()
            ).compare(
                    left.task().executionMetadata().executionId(),
                    right.task().executionMetadata().executionId()
            );

            if (idComparison != 0) {
                return idComparison;
            }

            return Integer.compare(
                    left.insertion(),
                    right.insertion()
            );
        };
    }

    private int executionRank(SchedulingTask task) {
        TaskExecutionStatus status = task.executionStatus();

        if (status == TaskExecutionStatus.IN_PROGRESS) {
            return 0;
        }

        if (status == TaskExecutionStatus.DISPATCHED) {
            return 1;
        }

        return 2;
    }

    private LocalDateTime executionOrderingTime(SchedulingTask task) {
        SchedulingTask.ExecutionMetadata metadata =
                task.executionMetadata();

        if (metadata == null) {
            return null;
        }

        return metadata.status() == TaskExecutionStatus.IN_PROGRESS
                ? metadata.startedAt()
                : metadata.dispatchedAt();
    }

    private boolean isValidTask(SchedulingTask task) {
        return task != null
                && task.requiredResource() != null
                && (
                task.durationSeconds() > 0
                        || task.isInProgress()
                        || task.isDispatched()
        );
    }

    private KitchenResourceType resolveBottleneckResource(
            Optional<ResourceBottleneck> bottleneck
    ) {
        if (bottleneck == null || bottleneck.isEmpty()) {
            return null;
        }

        return bottleneck
                .map(ResourceBottleneck::resource)
                .orElse(null);
    }

    private int countTasks(
            Map<KitchenResourceType, List<ScheduledResourceTask>> queues
    ) {
        int count = 0;

        for (List<ScheduledResourceTask> tasks : queues.values()) {
            count += tasks.size();
        }

        return count;
    }

    private record QueueEntry(
            SchedulingTask task,
            long effectiveDurationSeconds,
            int insertion
    ) {
    }
}
