package com.smartcanteen.backend.service.scheduling.impl;

import com.smartcanteen.backend.dto.scheduling.ResourceScheduleSnapshot;
import com.smartcanteen.backend.dto.scheduling.ResourceTimeline;
import com.smartcanteen.backend.dto.scheduling.ResourceTimelineSnapshot;
import com.smartcanteen.backend.dto.scheduling.ScheduledResourceTask;
import com.smartcanteen.backend.dto.scheduling.ScheduledTaskTimeline;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.service.scheduling.ResourceTimelineSchedulingService;
import org.springframework.stereotype.Service;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class ResourceTimelineSchedulingServiceImpl
        implements ResourceTimelineSchedulingService {

    @Override
    public ResourceTimelineSnapshot buildTimeline(
            ResourceScheduleSnapshot snapshot,
            LocalDateTime schedulingTime
    ) {
        Objects.requireNonNull(
                schedulingTime,
                "schedulingTime must not be null"
        );

        Map<KitchenResourceType, LocalDateTime> availableAt =
                initializeAvailability(schedulingTime);

        Map<KitchenResourceType, List<ScheduledTaskTimeline>> timelines =
                initializeTimelines();

        Map<Long, Integer> expectedTaskCount = new HashMap<>();
        Map<Long, Integer> finiteTaskCount = new HashMap<>();
        Map<Long, LocalDateTime> latestFiniteCompletion = new HashMap<>();
        Set<Long> unknownOrders = new HashSet<>();

        if (snapshot != null) {
            collectExpectedTasks(snapshot, expectedTaskCount);
            scheduleTasks(
                    snapshot,
                    schedulingTime,
                    availableAt,
                    timelines,
                    finiteTaskCount,
                    latestFiniteCompletion,
                    unknownOrders
            );
        }

        Map<Long, LocalDateTime> orderReadyAt = new HashMap<>();

        for (Map.Entry<Long, Integer> entry :
                expectedTaskCount.entrySet()) {
            Long orderId = entry.getKey();

            if (unknownOrders.contains(orderId)) {
                continue;
            }

            if (finiteTaskCount.getOrDefault(orderId, 0)
                    != entry.getValue()) {
                continue;
            }

            LocalDateTime completion =
                    latestFiniteCompletion.get(orderId);

            if (completion != null) {
                orderReadyAt.put(orderId, completion);
            }
        }

        Map<KitchenResourceType, ResourceTimeline> resourceTimelines =
                new EnumMap<>(KitchenResourceType.class);

        for (KitchenResourceType resource : KitchenResourceType.values()) {
            resourceTimelines.put(
                    resource,
                    new ResourceTimeline(
                            resource,
                            timelines.get(resource),
                            availableAt.get(resource)
                    )
            );
        }

        return new ResourceTimelineSnapshot(
                resourceTimelines,
                orderReadyAt,
                snapshot == null
                        ? null
                        : snapshot.bottleneckResource(),
                schedulingTime
        );
    }

    private Map<KitchenResourceType, LocalDateTime>
    initializeAvailability(LocalDateTime schedulingTime) {
        Map<KitchenResourceType, LocalDateTime> result =
                new EnumMap<>(KitchenResourceType.class);

        for (KitchenResourceType resource : KitchenResourceType.values()) {
            result.put(resource, schedulingTime);
        }

        return result;
    }

    private Map<KitchenResourceType, List<ScheduledTaskTimeline>>
    initializeTimelines() {
        Map<KitchenResourceType, List<ScheduledTaskTimeline>> result =
                new EnumMap<>(KitchenResourceType.class);

        for (KitchenResourceType resource : KitchenResourceType.values()) {
            result.put(resource, new ArrayList<>());
        }

        return result;
    }

    private void collectExpectedTasks(
            ResourceScheduleSnapshot snapshot,
            Map<Long, Integer> expectedTaskCount
    ) {
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            List<ScheduledResourceTask> tasks =
                    snapshot.tasksByResource().get(resource);

            if (tasks == null) {
                continue;
            }

            for (ScheduledResourceTask task : tasks) {
                if (isValidTask(task) && task.orderId() != null) {
                    expectedTaskCount.merge(
                            task.orderId(),
                            1,
                            Integer::sum
                    );
                }
            }
        }
    }

    private void scheduleTasks(
            ResourceScheduleSnapshot snapshot,
            LocalDateTime schedulingTime,
            Map<KitchenResourceType, LocalDateTime> availableAt,
            Map<KitchenResourceType, List<ScheduledTaskTimeline>> timelines,
            Map<Long, Integer> finiteTaskCount,
            Map<Long, LocalDateTime> latestFiniteCompletion,
            Set<Long> unknownOrders
    ) {
        for (KitchenResourceType resource : KitchenResourceType.values()) {
            List<ScheduledResourceTask> tasks =
                    snapshot.tasksByResource().get(resource);

            if (tasks == null || tasks.isEmpty()) {
                continue;
            }

            boolean hasUnknownActive = tasks.stream()
                    .filter(this::isValidTask)
                    .anyMatch(task ->
                            task.isInProgress()
                                    && task.isOverdueActive()
                    );

            if (hasUnknownActive) {
                scheduleBlockedResource(
                        tasks,
                        resource,
                        schedulingTime,
                        availableAt,
                        timelines,
                        unknownOrders
                );
                continue;
            }

            LocalDateTime current = schedulingTime;
            boolean blocked = false;

            for (ScheduledResourceTask task : tasks) {
                if (!isValidTask(task)) {
                    continue;
                }

                if (blocked) {
                    addUnknownTask(
                            task,
                            resource,
                            timelines,
                            unknownOrders
                    );
                    continue;
                }

                if (task.isOverdueActive()) {
                    ScheduledTaskTimeline timeline =
                            ScheduledTaskTimeline.fromSeconds(
                                    task.orderId(),
                                    task.orderItemId(),
                                    task.foodItemId(),
                                    resource,
                                    0L,
                                    task.sequence(),
                                    schedulingTime,
                                    null
                            );

                    timelines.get(resource).add(timeline);
                    blocked = true;
                    current = null;
                    availableAt.put(resource, null);
                    markUnknown(task, unknownOrders);
                    continue;
                }

                LocalDateTime end = safePlusSeconds(
                        current,
                        task.durationSeconds()
                );

                if (end == null) {
                    ScheduledTaskTimeline timeline =
                            ScheduledTaskTimeline.fromSeconds(
                                    task.orderId(),
                                    task.orderItemId(),
                                    task.foodItemId(),
                                    resource,
                                    task.durationSeconds(),
                                    task.sequence(),
                                    current,
                                    null
                            );

                    timelines.get(resource).add(timeline);
                    blocked = true;
                    current = null;
                    availableAt.put(resource, null);
                    markUnknown(task, unknownOrders);
                    continue;
                }

                ScheduledTaskTimeline timeline =
                        ScheduledTaskTimeline.fromSeconds(
                                task.orderId(),
                                task.orderItemId(),
                                task.foodItemId(),
                                resource,
                                task.durationSeconds(),
                                task.sequence(),
                                current,
                                end
                        );

                timelines.get(resource).add(timeline);
                current = end;
                availableAt.put(resource, current);

                markFinite(
                        task,
                        end,
                        finiteTaskCount,
                        latestFiniteCompletion
                );
            }
        }
    }

    private void scheduleBlockedResource(
            List<ScheduledResourceTask> tasks,
            KitchenResourceType resource,
            LocalDateTime schedulingTime,
            Map<KitchenResourceType, LocalDateTime> availableAt,
            Map<KitchenResourceType, List<ScheduledTaskTimeline>> timelines,
            Set<Long> unknownOrders
    ) {
        for (ScheduledResourceTask task : tasks) {
            if (!isValidTask(task)) {
                continue;
            }

            if (task.isActiveExecution()) {
                LocalDateTime start = task.isOverdueActive()
                        ? schedulingTime
                        : null;

                timelines.get(resource).add(
                        ScheduledTaskTimeline.fromSeconds(
                                task.orderId(),
                                task.orderItemId(),
                                task.foodItemId(),
                                resource,
                                task.isOverdueActive()
                                        ? 0L
                                        : task.durationSeconds(),
                                task.sequence(),
                                start,
                                null
                        )
                );
            }

            markUnknown(task, unknownOrders);
        }

        availableAt.put(resource, null);
    }

    private void addUnknownTask(
            ScheduledResourceTask task,
            KitchenResourceType resource,
            Map<KitchenResourceType, List<ScheduledTaskTimeline>> timelines,
            Set<Long> unknownOrders
    ) {
        if (task.isActiveExecution()) {
            timelines.get(resource).add(
                    ScheduledTaskTimeline.fromSeconds(
                            task.orderId(),
                            task.orderItemId(),
                            task.foodItemId(),
                            resource,
                            task.durationSeconds(),
                            task.sequence(),
                            null,
                            null
                    )
            );
        }

        markUnknown(task, unknownOrders);
    }

    private void markFinite(
            ScheduledResourceTask task,
            LocalDateTime end,
            Map<Long, Integer> finiteTaskCount,
            Map<Long, LocalDateTime> latestFiniteCompletion
    ) {
        if (task.orderId() == null) {
            return;
        }

        finiteTaskCount.merge(
                task.orderId(),
                1,
                Integer::sum
        );

        latestFiniteCompletion.merge(
                task.orderId(),
                end,
                (left, right) -> left.isAfter(right) ? left : right
        );
    }

    private void markUnknown(
            ScheduledResourceTask task,
            Set<Long> unknownOrders
    ) {
        if (task.orderId() != null) {
            unknownOrders.add(task.orderId());
        }
    }

    private boolean isValidTask(ScheduledResourceTask task) {
        return task != null
                && task.resource() != null
                && (
                task.durationSeconds() > 0
                        || task.isInProgress()
                        || task.isDispatched()
        );
    }

    private LocalDateTime safePlusSeconds(
            LocalDateTime start,
            long seconds
    ) {
        if (start == null || seconds < 0) {
            return null;
        }

        try {
            return start.plusSeconds(seconds);
        } catch (DateTimeException | ArithmeticException exception) {
            return null;
        }
    }
}
