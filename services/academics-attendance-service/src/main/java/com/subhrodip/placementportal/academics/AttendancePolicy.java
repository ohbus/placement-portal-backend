package com.subhrodip.placementportal.academics;

/** Institution policy for attendance shortage calculations. */
public record AttendancePolicy(int minimumAttendancePercent, int windowDays) {
    public AttendancePolicy {
        if (minimumAttendancePercent < 0 || minimumAttendancePercent > 100 || windowDays < 1) {
            throw new IllegalArgumentException("attendance policy is outside the supported bounds");
        }
    }

    public static AttendancePolicy defaults() {
        return new AttendancePolicy(75, 30);
    }
}
