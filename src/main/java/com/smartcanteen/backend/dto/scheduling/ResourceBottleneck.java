package com.smartcanteen.backend.dto.scheduling;

import com.smartcanteen.backend.entity.KitchenResourceType;

import java.util.Objects;

public final class ResourceBottleneck {

    private final KitchenResourceType resource;
    private final long workloadSeconds;
    private final double congestion;
    private final double pressure;

    public ResourceBottleneck(
            KitchenResourceType resource,
            long workloadMinutes,
            double congestion,
            double pressure
    ) {
        this.resource = resource;
        this.workloadSeconds =
                SchedulingDuration.minutesToSeconds(workloadMinutes);
        this.congestion = congestion;
        this.pressure = pressure;
    }

    private ResourceBottleneck(
            KitchenResourceType resource,
            long workloadSeconds,
            double congestion,
            double pressure,
            boolean seconds
    ) {
        this.resource = resource;
        this.workloadSeconds = workloadSeconds;
        this.congestion = congestion;
        this.pressure = pressure;
    }

    public static ResourceBottleneck fromSeconds(
            KitchenResourceType resource,
            long workloadSeconds,
            double congestion,
            double pressure
    ) {
        return new ResourceBottleneck(
                resource,
                SchedulingDuration.requireNonNegativeSeconds(
                        workloadSeconds
                ),
                congestion,
                pressure,
                true
        );
    }

    public KitchenResourceType resource() { return resource; }
    public long workloadSeconds() { return workloadSeconds; }

    public long workloadMinutes() {
        return SchedulingDuration.legacyPresentationMinutes(
                workloadSeconds
        );
    }

    public double congestion() { return congestion; }
    public double pressure() { return pressure; }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ResourceBottleneck that)) return false;
        return workloadSeconds == that.workloadSeconds
                && Double.compare(congestion, that.congestion) == 0
                && Double.compare(pressure, that.pressure) == 0
                && resource == that.resource;
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                resource, workloadSeconds, congestion, pressure
        );
    }
}
