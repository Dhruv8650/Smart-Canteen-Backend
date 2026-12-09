package com.smartcanteen.backend.experiment.e3;

import com.smartcanteen.backend.experiment.ExperimentWorkload;

import java.util.List;
import java.util.OptionalLong;
import java.util.Set;

/** Delegating adapter used only to measure real harness execution time. */
final class MeasuredExperimentalModelAdapter implements ExperimentalModelAdapter {

    private final ExperimentalModelAdapter delegate;
    private final TimingRecorder timing;

    MeasuredExperimentalModelAdapter(
            ExperimentalModelAdapter delegate,
            TimingRecorder timing
    ) {
        this.delegate = delegate;
        this.timing = timing;
    }

    @Override
    public ExperimentalModel model() {
        return delegate.model();
    }

    @Override
    public long predictSeconds(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds
    ) {
        return timing.prediction(() -> delegate.predictSeconds(input, virtualSeconds));
    }

    @Override
    public SchedulingDecision schedule(
            List<ExperimentWorkload.SchedulingInput> visibleInputs,
            long virtualSeconds,
            Set<String> completedItems,
            Set<String> activeItems
    ) {
        return timing.scheduling(() -> delegate.schedule(
                visibleInputs, virtualSeconds, completedItems, activeItems
        ));
    }

    @Override
    public void dispatch(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds,
            long predictedSeconds
    ) {
        timing.dispatch(() -> delegate.dispatch(
                input, virtualSeconds, predictedSeconds
        ));
    }

    @Override
    public void start(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds
    ) {
        timing.start(() -> delegate.start(input, virtualSeconds));
    }

    @Override
    public void complete(
            ExperimentWorkload.SchedulingInput input,
            long virtualSeconds
    ) {
        timing.complete(() -> delegate.complete(input, virtualSeconds));
    }

    @Override
    public OptionalLong learnedEstimate(
            ExperimentWorkload.SchedulingInput input
    ) {
        return delegate.learnedEstimate(input);
    }
}
