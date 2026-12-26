package com.irummate.domain.chatbot.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.LocalDate;

@Entity
@Table(name = "faq_daily_usage")
@IdClass(FaqDailyUsage.Key.class)
public class FaqDailyUsage {
    @Id
    @Column(name = "usage_date")
    private LocalDate usageDate;

    @Id
    @Column(name = "user_scope")
    private long userScope;

    @Column(name = "used_count", nullable = false)
    private int usedCount;

    public record Key(LocalDate usageDate, long userScope) implements Serializable {}
}
