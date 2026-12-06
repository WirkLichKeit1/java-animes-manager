package com.animeapi.controller;

import com.animeapi.dto.response.EpisodeResponse;
import com.animeapi.dto.response.PageResponse;
import com.animeapi.service.EpisodeService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Listagem global de episódios para o painel admin.
 * O EpisodeController só lista episódios por anime
 * (/api/animes/{animeId}/episodes), então a página /admin/episodes
 * do frontend não tinha de onde buscar todos os episódios.
 */
@RestController
@RequestMapping("/api/admin/episodes")
@RequiredArgsConstructor
public class AdminEpisodeController {

    private final EpisodeService episodeService;

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<PageResponse<EpisodeResponse>> findAll(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(episodeService.findAll(
                PageRequest.of(page, size, Sort.by("createdAt").descending())));
    }
}
