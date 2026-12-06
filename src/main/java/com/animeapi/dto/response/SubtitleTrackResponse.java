package com.animeapi.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Uma faixa de legenda disponível para o player.
 * {@code url} é o caminho relativo no backend
 * ({@code /subtitles/<episodeId>/<arquivo>.vtt}).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SubtitleTrackResponse {
    private String language;
    private String label;
    private String url;
}
