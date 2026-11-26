package com.subhrodip.placementportal.gateway;

import java.util.List;

public record AuditPage(List<AuditRecord> items, int limit, String nextCursor, boolean hasNext) {
}
