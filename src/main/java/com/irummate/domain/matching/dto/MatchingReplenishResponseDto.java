package com.irummate.domain.matching.dto;

public record MatchingReplenishResponseDto(int addedCount, int remainingSlots, long retryAfterSeconds) {
}
