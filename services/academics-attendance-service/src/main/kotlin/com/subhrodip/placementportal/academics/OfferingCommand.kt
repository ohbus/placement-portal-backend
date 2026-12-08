package com.subhrodip.placementportal.academics
import io.micronaut.core.annotation.Introspected
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
@Serdeable @Introspected data class OfferingCommand(val institutionId: UUID?, val termId: UUID?, val courseId: UUID?, val curriculumId: UUID?, val section: String?, val capacity: Int, val facultySubject: String?) {
    fun institutionId()=institutionId; fun termId()=termId; fun courseId()=courseId; fun curriculumId()=curriculumId; fun section()=section; fun capacity()=capacity; fun facultySubject()=facultySubject
    constructor(institutionId: UUID?, termId: UUID?, courseId: UUID?, section: String?, capacity: Int, facultySubject: String?) : this(institutionId, termId, courseId, null, section, capacity, facultySubject)
}
