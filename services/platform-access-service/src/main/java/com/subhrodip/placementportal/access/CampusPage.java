package com.subhrodip.placementportal.access;

import java.util.List;

public record CampusPage(List<Campus> items, int limit, String nextCursor, boolean hasNext) {
}
