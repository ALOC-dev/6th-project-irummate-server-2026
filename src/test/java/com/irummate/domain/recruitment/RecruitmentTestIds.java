package com.irummate.domain.recruitment;

import java.util.UUID;

public final class RecruitmentTestIds {

    private RecruitmentTestIds() {}

    // 같은 시각에 작성한 테스트 글의 UUID 정렬 순서를 고정한다.
    public static UUID postUuid(long value) {
        return new UUID(0L, value);
    }
}
