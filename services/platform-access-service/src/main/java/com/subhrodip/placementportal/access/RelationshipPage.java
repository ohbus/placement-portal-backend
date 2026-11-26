package com.subhrodip.placementportal.access;

import java.util.List;

public record RelationshipPage(List<AffiliationRelationship> items, int limit, String nextCursor, boolean hasNext) {
}
