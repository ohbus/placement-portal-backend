package com.subhrodip.placementportal.gateway;

import java.util.List;

public record CampusPage(List<Campus> items, int limit, String nextCursor, boolean hasNext) { }
