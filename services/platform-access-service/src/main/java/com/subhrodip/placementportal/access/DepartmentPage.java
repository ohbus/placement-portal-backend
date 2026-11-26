package com.subhrodip.placementportal.access;

import java.util.List;

public record DepartmentPage(List<Department> items, int limit, String nextCursor, boolean hasNext) {
}
