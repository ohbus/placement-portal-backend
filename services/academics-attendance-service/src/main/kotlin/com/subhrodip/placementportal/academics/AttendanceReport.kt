package com.subhrodip.placementportal.academics
import io.micronaut.serde.annotation.Serdeable
@Serdeable
data class AttendanceReport(val totalSessions: Long, val attendedSessions: Long, val absentSessions: Long, val attendancePercent: Int, val shortage: Boolean) { fun totalSessions()=totalSessions; fun attendedSessions()=attendedSessions; fun absentSessions()=absentSessions; fun attendancePercent()=attendancePercent; fun shortage()=shortage }
