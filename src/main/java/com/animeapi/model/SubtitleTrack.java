package com.animeapi.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * Uma faixa de legenda extraída do vídeo de um episódio, em WebVTT.
 *
 * Navegadores não expõem as legendas embutidas no container (ex.: MKV),
 * então o backend as extrai com ffprobe/ffmpeg no upload do vídeo e as
 * serve como arquivos {@code .vtt} em {@code /subtitles/<episodeId>/}.
 */
@Entity
@Table(name = "subtitle_tracks")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SubtitleTrack {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "episode_id", nullable = false)
    private Episode episode;

    /** Código do idioma do stream (ex.: "por", "eng") — "und" quando ausente. */
    @Column(length = 10)
    private String language;

    /** Rótulo exibido no player (título do stream ou nome do idioma). */
    @Column(length = 255)
    private String label;

    /** Nome do arquivo .vtt dentro de {@code subtitles/<episodeId>/}. */
    @Column(nullable = false, length = 500)
    private String filename;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    @Builder.Default
    private LocalDateTime updatedAt = LocalDateTime.now();

    @PreUpdate
    public void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }
}
