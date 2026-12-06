[🇧🇷 Ler em Português](README.md)

# anime-api

REST API for an anime streaming platform built with Spring Boot 3. Handles authentication, anime and episode management, video streaming with range request support, user activity tracking, and file storage on local disk (default, zero cost) or Cloudinary (optional).

> **Project status (Dec 2026):** project paused. The December 2026 revival left the full flow working in a local environment (Termux + MariaDB): multipart video upload, images served as static files, subtitles extracted to WebVTT, and a player with audio/subtitle/speed selection in the frontend. The zero-cost design is in `REDESIGN.md`.

## Tech stack

- **Java 17** + **Spring Boot 3.2**
- **Spring Security** with stateless JWT authentication
- **Spring Data JPA** + **MySQL** (Flyway migrations)
- **Caffeine** for in-memory caching
- **Bucket4j** for rate limiting on auth endpoints
- **Hibernate `@Formula`** for computed fields without N+1 queries
- **ffmpeg/ffprobe** (optional) for extracting embedded subtitles to WebVTT
- **Docker** with multi-stage build

## Requirements

- Java 17+
- Maven 3.9+
- MySQL 8+ (or compatible MariaDB)
- Docker (optional)
- ffmpeg (optional — only for extracting subtitles from videos; without it uploads still work, just without subtitles)

## Environment variables

| Variable | Description | Required |
|---|---|---|
| `DB_URL` | JDBC connection string (e.g. `jdbc:mysql://localhost:3306/anime_db?createDatabaseIfNotExist=true&useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true`) | Yes |
| `SPRING_DATASOURCE_USERNAME` | Database user | Yes |
| `SPRING_DATASOURCE_PASSWORD` | Database password | Yes |
| `JWT_SECRET` | Secret key for signing JWTs — use a strong random string (32+ chars, e.g. `openssl rand -hex 32`) | Yes |
| `STORAGE_TYPE` | `local` (default) or `cloudinary` | No |
| `STORAGE_LOCAL_PATH` | Base path for local storage (default: `/app/uploads`) | No |
| `CLOUDINARY_CLOUD_NAME` | Cloudinary account cloud name | Only if `STORAGE_TYPE=cloudinary` |
| `CLOUDINARY_API_KEY` | Cloudinary API Key | Only if `STORAGE_TYPE=cloudinary` |
| `CLOUDINARY_API_SECRET` | Cloudinary API Secret | Only if `STORAGE_TYPE=cloudinary` |

> **Warning:** never commit real credentials. Always use environment variables or a secrets manager. The database user and password can also be embedded in `DB_URL` itself (`jdbc:mysql://host:3306/anime_db?user=...&password=...`); in that case the `SPRING_DATASOURCE_*` variables are not needed.

## Running locally

```bash
# Export the variables (or put them in a start script)
export DB_URL='jdbc:mysql://localhost:3306/anime_db?createDatabaseIfNotExist=true&useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true'
export SPRING_DATASOURCE_USERNAME=anime
export SPRING_DATASOURCE_PASSWORD=anime123
export JWT_SECRET='<your-key>'
export STORAGE_LOCAL_PATH="$HOME/uploads"

mvn spring-boot:run

# Or build and run the JAR directly
mvn clean package -DskipTests
java -jar target/anime-api-1.0.0.jar
```

The API will be available at `http://localhost:8080`. `application.yml` does not read a `.env` file — variables must be exported in the environment (a `start.sh` with the `export`s above is the practical way to start the backend).

> **Important:** without `JWT_SECRET` the application won't even start — `JwtService` creation fails with `Could not resolve placeholder 'JWT_SECRET'` and Tomcat never starts. Changing `JWT_SECRET` invalidates existing login tokens.

## Running with Docker

```bash
docker build -t anime-api .

docker run -p 8080:8080 \
  -e DB_URL=jdbc:mysql://host:3306/animedb \
  -e SPRING_DATASOURCE_USERNAME=user \
  -e SPRING_DATASOURCE_PASSWORD=secret \
  -e JWT_SECRET=your-32-char-minimum-secret-key \
  -e STORAGE_TYPE=local \
  -e STORAGE_LOCAL_PATH=/app/uploads \
  anime-api
```

> The Docker image **does not include ffmpeg** — subtitle extraction is silently skipped in it (uploads still work, just without subtitles).

## Database migrations

Migrations are managed by Flyway and run automatically on startup:

- `V1__init_schema.sql` — initial schema (animes, episodes, users, favorites, history).
- `V2__subtitle_tracks.sql` — `subtitle_tracks` table (subtitles extracted from videos).

Migration V1 seeds two default users:

| Username | Password | Role |
|---|---|---|
| `admin` | `admin123` | `ADMIN` |
| `user` | `user123` | `USER` |

**Change these credentials before deploying to any environment.**

> **Known issue:** the BCrypt hashes in V1 **do not match** the documented passwords above (verified) — login with `admin`/`admin123` fails on a fresh install. Work around it by resetting the passwords directly in the database with valid BCrypt hashes. The definitive fix (a migration V2 with the correct hashes — V1 cannot be edited due to the checksum) is pending by maintainer decision.

## API overview

All endpoints are prefixed with `/api`.

### Authentication

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/api/auth/register` | Public | Register a new user |
| `POST` | `/api/auth/login` | Public | Login and receive a JWT |

### Animes

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/animes` | Public | List all animes (paginated) |
| `GET` | `/api/animes/search` | Public | Search by title, genre, status, year |
| `GET` | `/api/animes/genres` | Public | List all available genres |
| `GET` | `/api/animes/:id` | Public | Get anime by ID |
| `POST` | `/api/animes` | Admin | Create anime |
| `PUT` | `/api/animes/:id` | Admin | Update anime |
| `DELETE` | `/api/animes/:id` | Admin | Delete anime |
| `POST` | `/api/animes/:id/cover` | Admin | Upload cover image |
| `POST` | `/api/animes/:id/banner` | Admin | Upload banner image |

### Episodes

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/animes/:animeId/episodes` | Public | List published episodes |
| `GET` | `/api/animes/:animeId/episodes/paged` | Public | List episodes (paginated, includes drafts — used by the admin) |
| `GET` | `/api/animes/:animeId/episodes/:id` | Public | Get episode by ID |
| `GET` | `/api/animes/:animeId/episodes/:id/subtitles` | Public | List extracted subtitle tracks (`[{ language, label, url }]`) |
| `POST` | `/api/animes/:animeId/episodes` | Admin | Create episode |
| `PUT` | `/api/animes/:animeId/episodes/:id` | Admin | Update episode |
| `DELETE` | `/api/animes/:animeId/episodes/:id` | Admin | Delete episode |
| `POST` | `/api/animes/:animeId/episodes/:id/thumbnail` | Admin | Upload thumbnail |
| `POST` | `/api/animes/:animeId/episodes/:id/video` | Admin | Upload video (multipart, `file` field) |

### Admin

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/admin/episodes` | Admin | List all episodes (paginated, newest first) |

### Video upload (multipart, current flow)

The video is sent to the backend as multipart (`POST /api/animes/:animeId/episodes/:id/video`, `file` field, 2 GB limit) and saved to the configured storage. The episode is marked `READY` when the upload finishes, and embedded subtitles are extracted to WebVTT (if ffmpeg is available).

### Video upload via Cloudinary (legacy, not used by the frontend)

The endpoints below exist for compatibility, but the frontend no longer uses them since uploads became multipart. The old flow was browser → Cloudinary directly, with the backend only signing and confirming.

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/api/animes/:animeId/episodes/:id/video-signature` | Admin | Generate signature for direct Cloudinary upload |
| `POST` | `/api/animes/:animeId/episodes/:id/video-confirm` | Admin | Confirm the upload and mark the episode as READY |

**Old flow (legacy):**
1. Frontend calls `video-signature` → receives `{signature, timestamp, apiKey, cloudName, publicId}`
2. Cloudinary Upload Widget sends the file directly to Cloudinary using those parameters
3. Frontend calls `video-confirm` with the `publicId` returned by Cloudinary
4. Backend saves the `publicId` on the episode and sets the status to `READY`

### Video streaming

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/videos/stream/:episodeId` | Authenticated | Stream video with range request support |

Streaming supports the `Range` header for seek operations. Returns `206 Partial Content` for range requests and `200 OK` for full downloads. Video is streamed directly without loading the entire file into memory.

The view counter (`views`) adds **1 per playback start** — only when the requested range starts at byte 0. Each chunk/seek request from the browser does not add a view (before this, a single play counted dozens of views).

### Subtitles

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/animes/:animeId/episodes/:id/subtitles` | Public | List subtitle tracks (`[{ language, label, url }]`) |
| `GET` | `/subtitles/:episodeId/:file.vtt` | Public | Serve the WebVTT file |

When a video is uploaded, `SubtitleService` uses `ffprobe` to list embedded subtitle streams (e.g. MKV) and `ffmpeg` to convert each one to WebVTT under `<base-path>/subtitles/<episodeId>/`. Browsers do not expose subtitles embedded in the container — without this extraction the player could not offer them.

- Bitmap subtitles (PGS) are not extracted (no text conversion).
- If ffmpeg is not installed or extraction fails, only a warning is logged — the upload continues and the episode becomes `READY`, just without subtitles.
- An episode must be re-uploaded to gain subtitles; extraction is not retroactive. Replacing the video deletes the old subtitles; deleting the episode deletes the `.vtt` files with it.

### Static images

Covers, banners and thumbnails live under `<base-path>/images/` and are served directly by the backend at `/images/**` (public, no authentication), via `WebConfig`. The database stores the relative path (`images/xxx.jpg`) and the frontend resolves the URL from it.

### User features

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/favorites` | Authenticated | List favorites (paginated) |
| `POST` | `/api/favorites/:animeId` | Authenticated | Add to favorites |
| `DELETE` | `/api/favorites/:animeId` | Authenticated | Remove from favorites |
| `GET` | `/api/favorites/:animeId/check` | Authenticated | Check if favorited |
| `POST` | `/api/history` | Authenticated | Save watch progress |
| `GET` | `/api/history` | Authenticated | Get watch history (paginated) |

### Health check

| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/actuator/health` | Application health status |

## Authentication

Authenticated requests require a `Bearer` token in the `Authorization` header:

```
Authorization: Bearer <token>
```

Tokens expire after 24 hours. There is no refresh token mechanism — users must re-authenticate after expiry.

## Rate limiting

Login and registration endpoints (`/api/auth/**`) are limited to 10 requests per minute per IP address. Exceeding this returns HTTP `429 Too Many Requests`.

In a multi-instance deployment, replace the in-memory `ConcurrentHashMap` in `RateLimitFilter` with a distributed store such as Redis + Bucket4j's Redis integration.

## File storage

The API supports two storage backends, configured via `STORAGE_TYPE`:

### Local (`STORAGE_TYPE=local`, default)

Files are stored on the server under `STORAGE_LOCAL_PATH`:

```
uploads/
├── images/    # Covers, banners, thumbnails (served at /images/**)
├── videos/    # Episode video files (via /api/videos/stream/:id)
└── subtitles/ # Extracted WebVTT subtitles (served at /subtitles/**)
```

This is the mode used in the local environment (Termux) and the only one with zero cost. **Note:** on ephemeral platforms like Render, files are lost on every redeploy — local storage is only safe where the disk persists.

### Cloudinary (`STORAGE_TYPE=cloudinary`)

External CDN storage. Files are organized under:

```
darkjam/
├── images/   # Covers, banners, thumbnails
└── videos/   # Episode video files
```

Cloudinary public URLs are returned directly in API responses (`coverImageUrl`, `bannerImageUrl`, `thumbnailUrl` fields). The frontend uses these URLs directly — the backend is not involved in serving images.

To set up Cloudinary:
1. Create an account at [cloudinary.com](https://cloudinary.com) (free plan includes 25GB, but the per-file upload limit is 100MB)
2. Go to **Settings → Access Keys** and generate a key pair
3. Set the three environment variables (`CLOUD_NAME`, `API_KEY`, `API_SECRET`)

> **Important:** `CLOUDINARY_API_SECRET` and `CLOUDINARY_API_KEY` are different fields. Double-check the values when configuring — they appear side by side in the Cloudinary dashboard and are easy to mix up.

Tested video formats: `mp4`, `mkv`, `avi`, `webm` — what matters in practice is whether the browser can play the container/codec (MKV works in Chrome, for example). Multipart upload is limited to 2 GB (`spring.servlet.multipart`).

## Architecture decisions

**Multipart video upload through the backend** — the video is sent to the backend (2 GB limit) and saved to the configured storage; the episode is marked `READY` when it finishes. The old direct-to-Cloudinary upload flow (`video-signature`/`video-confirm`) is now legacy: it keeps the binary away from the server, but requires a Cloudinary account and the free plan limits each file to 100 MB — unworkable for long episodes. See `REDESIGN.md` for the zero-cost design and future steps.

**Streaming without buffering** — `VideoService` streams video via `InputStream.transferTo()` directly into the response `OutputStream`, without loading the entire file into memory. Supports files of any size. The endpoint uses `StreamingResponseBody` (async); `ASYNC` dispatches are allowed in `SecurityConfig`, because the completion dispatch re-runs the security chain without the JWT context — without that, every play polluted the log with `AccessDeniedException` after the response had already been sent.

**`@Formula` for episode count** — instead of loading the full episode collection to count it (`getEpisodes().size()`), a `@Formula` field runs a SQL subquery directly. This eliminates the N+1 query problem in anime listings.

**Subtitles extracted to WebVTT** — browsers do not expose subtitles embedded in MKV, so `SubtitleService` extracts each track with ffmpeg at upload time and serves the `.vtt` files as static resources. Extraction never fails the upload.

**JOIN FETCH to avoid LazyInitializationException** — `EpisodeRepository.findByIdWithAnime()` and `WatchHistoryRepository.findByUserIdWithEpisodeAndAnime()` load associations in a single query, preventing errors when accessing `episode.getAnime().getTitle()` outside an active JPA session.

**Storage cleanup on delete** — `AnimeService.delete()` and `EpisodeService.delete()` remove the storage files (images, videos and subtitles) before deleting the record, so no orphaned files waste space.

## Running tests

```bash
# All tests
mvn test

# Specific class
mvn test -Dtest=AnimeServiceTest
```

Tests use H2 in-memory database with Flyway disabled. The profile is configured in `src/test/resources/application-test.yml`. There are 45 tests (controllers + services). CI (`.github/workflows/backend-tests.yml`) runs `mvn test` on every push/PR to `main`.

## Project structure

```
src/main/java/com/animeapi/
├── config/          # Security, storage, and bean configuration
│   ├── SecurityConfig.java
│   ├── StorageConfig.java
│   └── WebConfig.java            # Handlers for /images/** and /subtitles/**
├── controller/      # REST controllers
│   ├── AdminEpisodeController.java  # GET /api/admin/episodes
│   ├── EpisodeController.java      # Episodes, upload, subtitles
│   ├── VideoController.java        # GET /api/videos/stream/:episodeId
│   └── ...
├── dto/
│   ├── request/     # Input objects with validation
│   └── response/    # Output objects
├── exception/       # Custom exceptions and global handler
├── model/           # JPA entities (includes SubtitleTrack)
├── repository/      # Spring Data repositories
├── security/        # JWT filter, JWT service, rate limiting
└── service/         # Business logic
    ├── StorageService.java           # Storage interface
    ├── LocalStorageService.java      # Local implementation
    ├── CloudinaryStorageService.java # Cloudinary implementation
    ├── SubtitleService.java          # Subtitle extraction (ffprobe/ffmpeg)
    ├── VideoService.java             # Streaming + view counting
    └── ...
```

## Deployment (Render)

1. Connect the repository to Render as a **Web Service**
2. Set the **Build Command**: `mvn clean package -DskipTests`
3. Set the **Start Command**: `java -jar target/anime-api-1.0.0.jar`
4. Add environment variables under **Environment**:
   - `DB_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` — database connection (e.g. Railway MySQL)
   - `JWT_SECRET` — long random string
   - `STORAGE_TYPE=local` (default) or `cloudinary` — with `local`, files are lost on every redeploy
   - If `STORAGE_TYPE=cloudinary`: `CLOUDINARY_CLOUD_NAME`, `CLOUDINARY_API_KEY`, `CLOUDINARY_API_SECRET`
5. Deploy

> There is no `mvnw` (Maven Wrapper) in this repository — use the `mvn` installed in the environment.
