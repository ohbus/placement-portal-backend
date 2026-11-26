package com.subhrodip.placementportal.gateway;

import java.util.List;

public record DepartmentPage(List<Department> items, int limit, String nextCursor, boolean hasNext) { }
