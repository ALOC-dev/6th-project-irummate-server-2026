package com.irummate.domain.admin.controller;

import com.irummate.domain.chatbot.dto.AdminFaqDtos.ActiveRequest;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.AddRequest;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.AddResponse;
import com.irummate.domain.chatbot.dto.AdminFaqDtos.ListResponse;
import com.irummate.domain.chatbot.init.DormitoryFaqSeeder;
import com.irummate.domain.chatbot.service.AdminFaqService;
import com.irummate.global.response.GlobalApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

@RestController
@RequestMapping("/api/admin/chatbot/faqs")
@RequiredArgsConstructor
public class AdminFaqController {
    private final AdminFaqService service;
    private final DormitoryFaqSeeder seeder;

    @GetMapping
    public GlobalApiResponse<ListResponse> list() {
        return GlobalApiResponse.success(HttpStatus.OK, "FAQ 목록 조회 완료", service.list());
    }

    @PostMapping
    public GlobalApiResponse<AddResponse> add(@Valid @RequestBody AddRequest request) {
        return GlobalApiResponse.success(HttpStatus.OK, "FAQ 추가 요청 처리 완료", service.add(request.faqs()));
    }

    @PostMapping("/seed")
    public GlobalApiResponse<SeedResponse> seed() throws IOException {
        return GlobalApiResponse.success(HttpStatus.OK, "FAQ 초기 적재 완료", new SeedResponse(seeder.seedIfEmpty()));
    }

    public record SeedResponse(int added) {}

    @PatchMapping("/{id}/active")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeActive(@PathVariable long id, @Valid @RequestBody ActiveRequest request) {
        service.changeActive(id, request.active());
    }
}
