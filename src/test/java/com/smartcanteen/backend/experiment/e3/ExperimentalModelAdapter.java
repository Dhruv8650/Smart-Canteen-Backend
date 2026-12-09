package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.dto.scheduling.ResourceScheduleSnapshot;
import com.smartcanteen.backend.dto.scheduling.ResourceTimelineSnapshot;
import com.smartcanteen.backend.dto.scheduling.SchedulingTask;
import com.smartcanteen.backend.entity.KitchenResourceType;
import com.smartcanteen.backend.experiment.ExperimentWorkload;

import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;

interface ExperimentalModelAdapter {

    ExperimentalModel model();

    long predictSeconds(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds
    );

    SchedulingDecision schedule(
            List<ExperimentWorkload.SchedulingInput> visibleInputs,
            long virtualSeconds,
            Set<String> completedItems,
            Set<String> activeItems
    );

    void dispatch(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds,
            long predictedSeconds
    );

    void start(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds
    );

    void complete(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds
    );

    OptionalLong learnedEstimate(
            ExperimentWorkload.SchedulingInput input
    );

    record SchedulingDecision(
            ResourceScheduleSnapshot resourceSchedule,
            ResourceTimelineSnapshot resourceTimeline,
            Map<Long, List<SchedulingTask>> tasksByOrderId,
            Map<KitchenResourceType, List<String>> queueItemIds
    ) {
    }
}
