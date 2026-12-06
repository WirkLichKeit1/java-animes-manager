-- Legendas extraídas dos vídeos (WebVTT) para o player do frontend.
-- Cada linha é uma faixa de legenda de um episódio; o arquivo .vtt fica
-- em <base-path>/subtitles/<episode_id>/<filename>.
CREATE TABLE subtitle_tracks (
    id           BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    episode_id   BIGINT       NOT NULL,
    language     VARCHAR(10),
    label        VARCHAR(255),
    filename     VARCHAR(500) NOT NULL,
    created_at   DATETIME     NOT NULL DEFAULT NOW(),
    updated_at   DATETIME     NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_subtitle_episode FOREIGN KEY (episode_id) REFERENCES episodes(id) ON DELETE CASCADE
);

CREATE INDEX idx_subtitle_tracks_episode_id ON subtitle_tracks(episode_id);
