package com.subhrodip.placementportal.academics;

public record AttendanceReport(long totalSessions, long attendedSessions, long absentSessions,
                               int attendancePercent, boolean shortage) {
}
