package com.irummate.domain.report.entity;
import com.fasterxml.jackson.annotation.JsonCreator;
public enum ReportStatus { PENDING, REVIEWED, ACTION_TAKEN, DISMISSED;
    @JsonCreator public static ReportStatus from(String value) { return valueOf(value); }
}
