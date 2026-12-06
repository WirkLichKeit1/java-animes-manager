package com.animeapi.service;

import com.animeapi.dto.request.VideoUploadConfirmRequest;
import com.animeapi.dto.response.VideoUploadSignatureResponse;
import com.animeapi.exception.ResourceNotFoundException;
import com.animeapi.exception.VideoProcessingException;
import com.animeapi.model.Episode;
import com.animeapi.model.VideoStatus;
import com.animeapi.repository.EpisodeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class VideoService {

    private static final List<String> ALLOWED_FORMATS = Arrays.asList("mp4", "mkv", "avi", "webm");
    private static final long CHUNK_SIZE = 2 * 1024 * 1024; // 2MB para streaming
    private static final long MAX_CHUNK = (long) Integer.MAX_VALUE;

    private final EpisodeRepository episodeRepository;
    private final StorageService storageService;

    /**
     * Gera uma assinatura HMAC-SHA256 para upload direto ao Cloudinary.
     *
     * O frontend usa os dados retornados para enviar o vídeo diretamente
     * para api.cloudinary.com — o arquivo nunca passa pelo servidor Render.
     *
     * Fluxo completo:
     * 1. Frontend chama este endpoint → recebe {signature, timestamp, apiKey, cloudName, publicId}
     * 2. Frontend faz POST multipart direto para Cloudinary com o arquivo + esses dados
     * 3. Cloudinary valida a assinatura e armazena o vídeo
     * 4. Frontend chama confirmUpload() com o publicId retornado pelo Cloudinary
     * 5. Backend salva o publicId no episódio e marca como READY
     */
    @Transactional
    public VideoUploadSignatureResponse generateUploadSignature(Long episodeId) {
        Episode episode = getEpisodeOrThrow(episodeId);

        // NÃO apaga mais o vídeo antigo aqui: se o upload novo falhar ou for
        // abandonado, o episódio ficaria sem vídeo nenhum. O vídeo antigo
        // só é apagado em confirmUpload(), depois que o novo upload foi
        // validado (ver confirmUpload abaixo).
        episode.setVideoStatus(VideoStatus.PROCESSING);
        episodeRepository.save(episode);

        VideoUploadSignatureResponse signature = storageService.generateUploadSignature("videos");

        log.info("Upload signature generated for episode {}: publicId={}",
                episodeId, signature.getPublicId());
        return signature;
    }

    /**
     * Chamado pelo frontend após o upload direto ao Cloudinary ser concluído.
     * Valida que o arquivo realmente existe no storage antes de confiar no
     * publicId enviado pelo cliente, e só então substitui o vídeo antigo
     * (se houver) e marca o episódio como READY.
     */
    @Transactional
    public void confirmUpload(Long episodeId, VideoUploadConfirmRequest request) {
        Episode episode = getEpisodeOrThrow(episodeId);
        String newPublicId = request.getPublicId();

        // Não confia cegamente no publicId do cliente: o arquivo precisa
        // existir de fato no storage, senão o episódio ficaria READY
        // apontando para um vídeo inexistente.
        if (!storageService.exists(newPublicId)) {
            throw new VideoProcessingException(
                    "Uploaded video not found in storage: " + newPublicId);
        }

        // Só apaga o vídeo antigo depois que o novo foi validado — e apenas
        // se for diferente do novo (evita apagar o próprio arquivo que
        // acabou de ser confirmado).
        String oldPublicId = episode.getVideoFilename();
        if (oldPublicId != null && !oldPublicId.equals(newPublicId)) {
            storageService.delete(oldPublicId);
        }

        episode.setVideoFilename(newPublicId);
        episode.setVideoStatus(VideoStatus.READY);
        episodeRepository.save(episode);

        log.info("Video confirmed for episode {}: {}", episodeId, newPublicId);
    }

    @Transactional
    public ResponseEntity<StreamingResponseBody> streamVideo(Long episodeId, String rangeHeader) {
        Episode episode = getEpisodeOrThrow(episodeId);

        if (episode.getVideoStatus() != VideoStatus.READY) {
            throw new VideoProcessingException("Video is not ready for streaming");
        }

        String filename = episode.getVideoFilename();
        long fileSize = storageService.getFileSize(filename);
        String contentType = resolveContentType(filename);

        // Interpreta o range ANTES de contar a view: o player pede o vídeo
        // em vários pedaços (um request por chunk/seek) e contar cada um
        // explodia o contador (1 play = 118 views). Conta só o início da
        // reprodução: sem header Range (arquivo inteiro a partir do byte 0)
        // ou range começando no byte 0 com mais de 2 bytes. O Chrome faz
        // primeiro um probe "bytes=0-1" (2 bytes, só para identificar o
        // conteúdo) — esse não conta. Um seek de volta para o 0 conta de
        // novo (é um rewatch). Um range inválido lança exceção antes de
        // contar, então também não soma view.
        final long[] range = rangeHeader == null ? null : parseRange(rangeHeader, fileSize);
        if (range == null || (range[0] == 0 && (range[1] - range[0] + 1) > 2)) {
            episodeRepository.incrementViews(episodeId);
        }

        if (range == null) {
            StreamingResponseBody body = outputStream -> {
                try (InputStream is = storageService.load(filename)) {
                    is.transferTo(outputStream);
                } catch (IOException e) {
                    throw new VideoProcessingException("Failed to stream video", e);
                }
            };
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_TYPE, contentType)
                    .header(HttpHeaders.CONTENT_LENGTH, String.valueOf(fileSize))
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .body(body);
        }

        long start = range[0];
        long end = range[1];
        long contentLength = end - start + 1;

        if (contentLength > MAX_CHUNK) {
            end = start + MAX_CHUNK - 1;
            contentLength = MAX_CHUNK;
        }

        final long finalStart = start;
        final long finalContentLength = contentLength;
        final long finalEnd = end;

        StreamingResponseBody body = outputStream -> {
            try (InputStream is = storageService.load(filename)) {
                // InputStream.skip() não garante que todos os bytes sejam
                // pulados numa única chamada (pode retornar menos, ou 0).
                // Avança em loop até a posição desejada ou EOF.
                skipFully(is, finalStart);
                byte[] buffer = new byte[8192];
                long remaining = finalContentLength;
                int read;
                while (remaining > 0 &&
                        (read = is.read(buffer, 0, (int) Math.min(buffer.length, remaining))) != -1) {
                    outputStream.write(buffer, 0, read);
                    remaining -= read;
                }
            } catch (IOException e) {
                throw new VideoProcessingException("Failed to stream video chunk", e);
            }
        };

        return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                .header(HttpHeaders.CONTENT_TYPE, contentType)
                .header(HttpHeaders.CONTENT_LENGTH, String.valueOf(finalContentLength))
                .header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + finalEnd + "/" + fileSize)
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .body(body);
    }

    /**
     * Interpreta o header HTTP Range no formato "bytes=<start>-<end>".
     * Formas aceitas:
     * <ul>
     *   <li>"bytes=100-" — do byte 100 até o fim do arquivo;</li>
     *   <li>"bytes=-500" — os últimos 500 bytes do arquivo (range sufixo);</li>
     *   <li>"bytes=100-199" — intervalo fechado.</li>
     * </ul>
     * Qualquer formato fora disso (sem o prefixo "bytes=", sem o "-",
     * valores não numéricos, intervalos vazios ou fora do arquivo) lança
     * {@link VideoProcessingException} com mensagem clara.
     */
    private long[] parseRange(String rangeHeader, long fileSize) {
        if (rangeHeader == null || !rangeHeader.startsWith("bytes=")) {
            throw new VideoProcessingException("Invalid range header: " + rangeHeader);
        }

        String range = rangeHeader.substring("bytes=".length()).trim();
        int dash = range.indexOf('-');
        if (dash < 0) {
            throw new VideoProcessingException("Invalid range header (missing '-'): " + rangeHeader);
        }

        String startPart = range.substring(0, dash).trim();
        String endPart = range.substring(dash + 1).trim();

        final long start;
        final long end;
        try {
            if (startPart.isEmpty()) {
                // Range sufixo: "bytes=-500" = últimos 500 bytes.
                if (endPart.isEmpty()) {
                    throw new VideoProcessingException("Invalid range header (empty range): " + rangeHeader);
                }
                long suffixLength = Long.parseLong(endPart);
                if (suffixLength <= 0) {
                    throw new VideoProcessingException("Invalid range header (suffix must be positive): " + rangeHeader);
                }
                start = Math.max(0, fileSize - suffixLength);
                end = fileSize - 1;
            } else {
                start = Long.parseLong(startPart);
                end = endPart.isEmpty()
                        ? Math.min(start + CHUNK_SIZE - 1, fileSize - 1)
                        : Long.parseLong(endPart);
            }
        } catch (NumberFormatException e) {
            throw new VideoProcessingException("Invalid range header (not a number): " + rangeHeader, e);
        }

        if (start < 0 || start >= fileSize || end >= fileSize || start > end) {
            throw new VideoProcessingException("Invalid range: " + rangeHeader);
        }
        return new long[]{start, end};
    }

    /**
     * Avança o InputStream exatamente {@code bytesToSkip} bytes, em loop.
     * {@link InputStream#skip(long)} pode pular menos do que o pedido (ou
     * zero) numa única chamada; sem o loop, o streaming começaria na
     * posição errada. Lança erro se o stream terminar antes da posição.
     */
    private void skipFully(InputStream is, long bytesToSkip) throws IOException {
        long remaining = bytesToSkip;
        while (remaining > 0) {
            long skipped = is.skip(remaining);
            if (skipped == 0) {
                // Alguns streams retornam 0 sem estar em EOF: força progresso
                // lendo (e descartando) um byte.
                if (is.read() == -1) {
                    throw new IOException(
                            "Unexpected end of stream while skipping to position " + bytesToSkip);
                }
                remaining--;
            } else {
                remaining -= skipped;
            }
        }
    }

    private String resolveContentType(String filename) {
        if (filename.endsWith(".mp4"))  return "video/mp4";
        if (filename.endsWith(".webm")) return "video/webm";
        if (filename.endsWith(".mkv"))  return "video/x-matroska";
        return "video/mp4";
    }

    private Episode getEpisodeOrThrow(Long episodeId) {
        return episodeRepository.findById(episodeId)
                .orElseThrow(() -> new ResourceNotFoundException("Episode", episodeId));
    }
}