package com.subhrodip.placementportal.gateway;

import java.util.List;

public record InstitutionPage(List<Institution> items, int limit, String nextCursor, boolean hasNext) {
}
