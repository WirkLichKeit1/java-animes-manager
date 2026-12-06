package com.animeapi.service;

import com.animeapi.dto.response.SubtitleTrackResponse;
import com.animeapi.model.Episode;
import com.animeapi.model.SubtitleTrack;
import com.animeapi.repository.SubtitleTrackRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Extrai as legendas embutidas de vídeos (ex.: MKV) para WebVTT, para o
 * player do frontend — navegadores não expõem as legendas embutidas no
 * container, então elas precisam ser extraídas para arquivos {@code .vtt}.
 *
 * Usa ffprobe (lista os streams de legenda) + ffmpeg (converte cada um
 * para WebVTT). Requer ffmpeg instalado na máquina do backend
 * (Termux: {@code pkg install ffmpeg}).
 *
 * Degradação graciosa: se ffprobe/ffmpeg não estiverem instalados, se o
 * vídeo não tiver legenda embutida ou se a extração falhar, apenas loga —
 * o upload continua funcionando e o episódio fica READY, só sem legendas.
 * Os métodos públicos deste serviço nunca deixam uma exceção escapar para
 * o chamador.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SubtitleService {

    private static final Map<String, String> LANGUAGE_NAMES = Map.ofEntries(
            Map.entry("por", "Português"),
            Map.entry("pt", "Português"),
            Map.entry("eng", "English"),
            Map.entry("en", "English"),
            Map.entry("spa", "Español"),
            Map.entry("es", "Español"),
            Map.entry("fre", "Français"),
            Map.entry("fra", "Français"),
            Map.entry("fr", "Français"),
            Map.entry("ger", "Deutsch"),
            Map.entry("deu", "Deutsch"),
            Map.entry("de", "Deutsch"),
            Map.entry("ita", "Italiano"),
            Map.entry("it", "Italiano"),
            Map.entry("jpn", "日本語"),
            Map.entry("ja", "日本語"),
            Map.entry("kor", "한국어"),
            Map.entry("ko", "한국어"),
            Map.entry("rus", "Русский"),
            Map.entry("ru", "Русский"),
            Map.entry("chi", "中文"),
            Map.entry("zh", "中文")
    );

    @Value("${app.storage.local.base-path:./uploads}")
    private String localBasePath;

    private final SubtitleTrackRepository subtitleTrackRepository;
    private final ObjectMapper objectMapper;

    /**
     * Extrai as legendas de um arquivo de vídeo local para WebVTT e
     * persiste as faixas do episódio. Nunca lança exceção.
     *
     * @param episode       o episódio dono das legendas
     * @param videoFilename caminho relativo do vídeo no storage local
     *                      (ex.: {@code videos/<uuid>.mkv})
     */
    @Transactional
    public void extractSubtitles(Episode episode, String videoFilename) {
        try {
            doExtractSubtitles(episode, videoFilename);
        } catch (Exception e) {
            log.warn("Falha ao extrair legendas do episódio {} (upload continua sem legendas): {}",
                    episode.getId(), e.getMessage());
        }
    }

    /**
     * Apaga as faixas de legenda de um episódio, incluindo os arquivos
     * .vtt no disco. Nunca lança exceção.
     */
    @Transactional
    public void deleteSubtitlesForEpisode(Long episodeId) {
        try {
            doDeleteSubtitlesForEpisode(episodeId);
        } catch (Exception e) {
            log.warn("Falha ao apagar legendas do episódio {}: {}", episodeId, e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public List<SubtitleTrackResponse> listSubtitles(Long episodeId) {
        return subtitleTrackRepository.findByEpisodeIdOrderByIdAsc(episodeId).stream()
                .map(t -> new SubtitleTrackResponse(
                        t.getLanguage(),
                        t.getLabel(),
                        "/subtitles/" + episodeId + "/" + t.getFilename()))
                .toList();
    }

    private void doExtractSubtitles(Episode episode, String videoFilename) throws IOException {
        Path videoFile = resolveVideoFile(videoFilename);
        if (!Files.isRegularFile(videoFile)) {
            // Storage remoto (ex.: Cloudinary) ou arquivo ausente: não há
            // arquivo local para extrair.
            log.info("Sem arquivo local para extrair legendas do episódio {} ({}), pulando",
                    episode.getId(), videoFilename);
            return;
        }

        List<SubtitleStream> streams = probeSubtitleStreams(videoFile);
        if (streams.isEmpty()) {
            log.info("Nenhuma legenda embutida no vídeo do episódio {}", episode.getId());
            return;
        }

        Path subtitlesDir = subtitlesDir(episode.getId());
        Files.createDirectories(subtitlesDir);

        Set<String> usedNames = new HashSet<>();
        List<SubtitleTrack> tracks = new ArrayList<>();
        int n = 0;
        for (SubtitleStream stream : streams) {
            n++;
            String language = stream.language() != null && !stream.language().isBlank()
                    ? stream.language()
                    : "und";
            String fileName = language + ".vtt";
            if (!usedNames.add(fileName)) {
                // Dois streams com o mesmo idioma: desambigua com o índice.
                fileName = language + "-" + stream.index() + ".vtt";
                usedNames.add(fileName);
            }
            Path output = subtitlesDir.resolve(fileName);
            if (!convertToVtt(videoFile, stream.index(), output)) {
                // Ex.: legenda bitmap (PGS/DVD) não converte para texto.
                continue;
            }
            String label = stream.title() != null && !stream.title().isBlank()
                    ? stream.title()
                    : LANGUAGE_NAMES.getOrDefault(language,
                            "und".equals(language) ? "Legenda " + n : language);
            tracks.add(SubtitleTrack.builder()
                    .episode(episode)
                    .language(language)
                    .label(label)
                    .filename(fileName)
                    .build());
        }

        if (!tracks.isEmpty()) {
            subtitleTrackRepository.saveAll(tracks);
            log.info("Extraídas {} legenda(s) do episódio {}: {}", tracks.size(), episode.getId(),
                    tracks.stream().map(SubtitleTrack::getFilename).toList());
        }
    }

    private void doDeleteSubtitlesForEpisode(Long episodeId) throws IOException {
        List<SubtitleTrack> tracks = subtitleTrackRepository.findByEpisodeIdOrderByIdAsc(episodeId);
        if (tracks.isEmpty()) {
            return;
        }
        Path subtitlesDir = subtitlesDir(episodeId);
        for (SubtitleTrack track : tracks) {
            try {
                Path file = subtitlesDir.resolve(track.getFilename()).normalize();
                if (file.startsWith(subtitlesDir)) {
                    Files.deleteIfExists(file);
                }
            } catch (IOException e) {
                log.warn("Falha ao apagar legenda {} do episódio {}: {}",
                        track.getFilename(), episodeId, e.getMessage());
            }
        }
        subtitleTrackRepository.deleteAll(tracks);
        log.info("Apagadas {} legenda(s) do episódio {}", tracks.size(), episodeId);
    }

    /**
     * Lista os streams de legenda do vídeo com ffprobe (JSON).
     * Retorna lista vazia se o ffprobe não existir ou falhar.
     */
    private List<SubtitleStream> probeSubtitleStreams(Path videoFile) {
        try {
            Process process = new ProcessBuilder(
                    "ffprobe", "-v", "quiet",
                    "-print_format", "json",
                    "-show_streams", "-select_streams", "s",
                    videoFile.toString())
                    .redirectErrorStream(true)
                    .start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            boolean finished = process.waitFor(60, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                log.warn("ffprobe excedeu o tempo limite para {}", videoFile);
                return List.of();
            }
            if (process.exitValue() != 0) {
                log.warn("ffprobe falhou para {} (exit {}): {}", videoFile, process.exitValue(), output.trim());
                return List.of();
            }
            List<SubtitleStream> streams = new ArrayList<>();
            for (JsonNode node : objectMapper.readTree(output).path("streams")) {
                if (!"subtitle".equals(node.path("codec_type").asText())) {
                    continue;
                }
                JsonNode tags = node.path("tags");
                streams.add(new SubtitleStream(
                        node.path("index").asInt(),
                        tags.path("language").asText(null),
                        tags.path("title").asText(null)));
            }
            return streams;
        } catch (IOException e) {
            // ffprobe não instalado ou erro ao executar.
            log.warn("ffprobe indisponível ou falhou para {}: {} (legendas não extraídas)",
                    videoFile, e.getMessage());
            return List.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("ffprobe interrompido para {}", videoFile);
            return List.of();
        }
    }

    /**
     * Converte um stream de legenda para WebVTT com ffmpeg.
     * Retorna false se a conversão falhar (ex.: legenda bitmap).
     */
    private boolean convertToVtt(Path videoFile, int streamIndex, Path output) {
        try {
            Files.createDirectories(output.getParent());
            Process process = new ProcessBuilder(
                    "ffmpeg", "-y", "-v", "error",
                    "-i", videoFile.toString(),
                    "-map", "0:" + streamIndex,
                    output.toString())
                    .redirectErrorStream(true)
                    .start();
            String logOutput = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            boolean finished = process.waitFor(5, TimeUnit.MINUTES);
            if (!finished) {
                process.destroyForcibly();
                log.warn("ffmpeg excedeu o tempo limite ao extrair legenda {} de {}", streamIndex, videoFile);
                Files.deleteIfExists(output);
                return false;
            }
            if (process.exitValue() != 0 || !Files.exists(output) || Files.size(output) == 0) {
                log.warn("ffmpeg não conseguiu extrair a legenda {} de {} (exit {}): {}",
                        streamIndex, videoFile, process.exitValue(), logOutput.trim());
                Files.deleteIfExists(output);
                return false;
            }
            return true;
        } catch (IOException e) {
            // ffmpeg não instalado ou erro ao executar.
            log.warn("ffmpeg indisponível ou falhou ao extrair legenda {} de {}: {}",
                    streamIndex, videoFile, e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("ffmpeg interrompido ao extrair legenda {} de {}", streamIndex, videoFile);
            return false;
        }
    }

    private Path subtitlesDir(Long episodeId) {
        return Paths.get(localBasePath).toAbsolutePath().normalize()
                .resolve("subtitles")
                .resolve(String.valueOf(episodeId));
    }

    /** Mesmo cuidado do LocalStorageService: nunca resolve fora do base path. */
    private Path resolveVideoFile(String videoFilename) {
        Path base = Paths.get(localBasePath).toAbsolutePath().normalize();
        Path file = base.resolve(videoFilename).normalize();
        if (!file.startsWith(base)) {
            throw new IllegalArgumentException("Path traversal attempt detected for: " + videoFilename);
        }
        return file;
    }

    private record SubtitleStream(int index, String language, String title) {
    }
}
