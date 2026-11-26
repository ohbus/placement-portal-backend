package com.subhrodip.placementportal.access;

import java.util.List;

public record AuditPage(List<AuditRecord> items, int limit, String nextCursor, boolean hasNext) {
}
