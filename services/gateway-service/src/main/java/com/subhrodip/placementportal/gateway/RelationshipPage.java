package com.subhrodip.placementportal.gateway;

import java.util.List;

public record RelationshipPage(List<Relationship> items, int limit, String nextCursor, boolean hasNext) { }
