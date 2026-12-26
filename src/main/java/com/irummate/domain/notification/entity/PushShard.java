package com.irummate.domain.notification.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "push_shards", check = @CheckConstraint(name = "chk_push_shard_capacity", constraint = "capacity > 0"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PushShard {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private int capacity;
}
