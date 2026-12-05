package com.smartcanteen.backend.dto.scheduling;

public final class SchedulingDuration {

    public static final long SECONDS_PER_MINUTE = 60L;

    private SchedulingDuration() {
    }

    public static long minutesToSeconds(long minutes) {

        return Math.multiplyExact(
                minutes,
                SECONDS_PER_MINUTE
        );
    }

    public static long secondsToMinutesCeiling(long seconds) {

        if (seconds < 0) {
            throw new IllegalArgumentException(
                    "Duration seconds cannot be negative"
            );
        }

        if (seconds == 0) {
            return 0L;
        }

        return ((seconds - 1) / SECONDS_PER_MINUTE) + 1;
    }

    public static int secondsToMinutesCeilingInt(long seconds) {

        return Math.toIntExact(
                secondsToMinutesCeiling(seconds)
        );
    }

    static long legacyPresentationMinutes(long seconds) {

        if (seconds < 0) {
            return seconds / SECONDS_PER_MINUTE;
        }

        return secondsToMinutesCeiling(seconds);
    }

    static long requireNonNegativeSeconds(long seconds) {

        if (seconds < 0) {
            throw new IllegalArgumentException(
                    "Duration seconds cannot be negative"
            );
        }

        return seconds;
    }
}