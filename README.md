[🇺🇸 Read in English](README.en.md)

# anime-api

API REST para uma plataforma de streaming de animes construída com Spring Boot 3. Gerencia autenticação, cadastro de animes e episódios, streaming de vídeo com suporte a range requests, rastreamento de atividade dos usuários e armazenamento de arquivos em disco local (padrão, custo zero) ou Cloudinary (opcional).

> **Estado do projeto (dez/2026):** projeto em pausa. A retomada de dezembro/2026 deixou o fluxo completo funcionando em ambiente local (Termux + MariaDB): upload de vídeo por multipart, imagens servidas como arquivos estáticos, legendas extraídas para WebVTT e player com seleção de áudio/legenda/velocidade no frontend. O desenho de custo zero está em `REDESIGN.md`.

## Stack

- **Java 17** + **Spring Boot 3.2**
- **Spring Security** com autenticação JWT stateless
- **Spring Data JPA** + **MySQL** (migrações via Flyway)
- **Caffeine** para cache em memória
- **Bucket4j** para rate limiting nos endpoints de autenticação
- **Hibernate `@Formula`** para campos computados sem N+1 queries
- **ffmpeg/ffprobe** (opcional) para extração de legendas embutidas para WebVTT
- **Docker** com build multi-stage

## Requisitos

- Java 17+
- Maven 3.9+
- MySQL 8+ (ou MariaDB compatível)
- Docker (opcional)
- ffmpeg (opcional — só para extrair legendas dos vídeos; sem ele o upload funciona, só fica sem legenda)

## Variáveis de ambiente

| Variável | Descrição | Obrigatória |
|---|---|---|
| `DB_URL` | String de conexão JDBC (ex: `jdbc:mysql://localhost:3306/anime_db?createDatabaseIfNotExist=true&useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true`) | Sim |
| `SPRING_DATASOURCE_USERNAME` | Usuário do banco | Sim |
| `SPRING_DATASOURCE_PASSWORD` | Senha do banco | Sim |
| `JWT_SECRET` | Chave para assinatura dos JWTs — use uma string aleatória forte (32+ caracteres, ex: `openssl rand -hex 32`) | Sim |
| `STORAGE_TYPE` | `local` (padrão) ou `cloudinary` | Não |
| `STORAGE_LOCAL_PATH` | Caminho base do armazenamento local (padrão: `/app/uploads`) | Não |
| `CLOUDINARY_CLOUD_NAME` | Cloud name da conta Cloudinary | Apenas se `STORAGE_TYPE=cloudinary` |
| `CLOUDINARY_API_KEY` | API Key do Cloudinary | Apenas se `STORAGE_TYPE=cloudinary` |
| `CLOUDINARY_API_SECRET` | API Secret do Cloudinary | Apenas se `STORAGE_TYPE=cloudinary` |

> **Atenção:** nunca commite credenciais reais. Use sempre variáveis de ambiente ou um gerenciador de secrets. O usuário e a senha do banco também podem ir embutidos na própria `DB_URL` (`jdbc:mysql://host:3306/anime_db?user=...&password=...`); nesse caso as variáveis `SPRING_DATASOURCE_*` não são necessárias.

## Executando localmente

```bash
# Exporte as variáveis (ou coloque-as num script de start)
export DB_URL='jdbc:mysql://localhost:3306/anime_db?createDatabaseIfNotExist=true&useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true'
export SPRING_DATASOURCE_USERNAME=anime
export SPRING_DATASOURCE_PASSWORD=anime123
export JWT_SECRET='<sua-chave>'
export STORAGE_LOCAL_PATH="$HOME/uploads"

mvn spring-boot:run

# Ou compile e execute o JAR diretamente
mvn clean package -DskipTests
java -jar target/anime-api-1.0.0.jar
```

A API estará disponível em `http://localhost:8080`. O `application.yml` não lê arquivo `.env` — as variáveis precisam estar exportadas no ambiente (um `start.sh` com os `export`s acima é o jeito prático de subir o backend).

> **Importante:** sem `JWT_SECRET` a aplicação nem sobe — a criação do `JwtService` falha com `Could not resolve placeholder 'JWT_SECRET'` e o Tomcat não inicia. Trocar o `JWT_SECRET` invalida os tokens de login existentes.

## Executando com Docker

```bash
docker build -t anime-api .

docker run -p 8080:8080 \
  -e DB_URL=jdbc:mysql://host:3306/animedb \
  -e SPRING_DATASOURCE_USERNAME=usuario \
  -e SPRING_DATASOURCE_PASSWORD=senha \
  -e JWT_SECRET=sua-chave-secreta-32-chars-minimo \
  -e STORAGE_TYPE=local \
  -e STORAGE_LOCAL_PATH=/app/uploads \
  anime-api
```

> A imagem Docker **não inclui o ffmpeg** — a extração de legendas é ignorada silenciosamente nela (o upload continua funcionando, só sem legendas).

## Migrações de banco

As migrações são gerenciadas pelo Flyway e executadas automaticamente na inicialização:

- `V1__init_schema.sql` — schema inicial (animes, episódios, usuários, favoritos, histórico).
- `V2__subtitle_tracks.sql` — tabela `subtitle_tracks` (legendas extraídas dos vídeos).

A migração V1 cria dois usuários padrão:

| Usuário | Senha | Perfil |
|---|---|---|
| `admin` | `admin123` | `ADMIN` |
| `user` | `user123` | `USER` |

**Altere essas credenciais antes de fazer deploy em qualquer ambiente.**

> **Problema conhecido:** os hashes BCrypt da V1 **não correspondem** às senhas documentadas acima (verificado) — o login com `admin`/`admin123` falha numa instalação nova. Contorne resetando as senhas direto no banco com hashes BCrypt válidos. A correção definitiva (migration V2 com os hashes certos — a V1 não pode ser editada por causa do checksum) está pendente por decisão do mantenedor.

## Visão geral da API

Todos os endpoints têm o prefixo `/api`.

### Autenticação

| Método | Endpoint | Auth | Descrição |
|---|---|---|---|
| `POST` | `/api/auth/register` | Pública | Cadastrar novo usuário |
| `POST` | `/api/auth/login` | Pública | Login e recebimento do JWT |

### Animes

| Método | Endpoint | Auth | Descrição |
|---|---|---|---|
| `GET` | `/api/animes` | Pública | Listar todos os animes (paginado) |
| `GET` | `/api/animes/search` | Pública | Buscar por título, gênero, status, ano |
| `GET` | `/api/animes/genres` | Pública | Listar todos os gêneros disponíveis |
| `GET` | `/api/animes/:id` | Pública | Buscar anime por ID |
| `POST` | `/api/animes` | Admin | Criar anime |
| `PUT` | `/api/animes/:id` | Admin | Atualizar anime |
| `DELETE` | `/api/animes/:id` | Admin | Deletar anime |
| `POST` | `/api/animes/:id/cover` | Admin | Upload de imagem de capa |
| `POST` | `/api/animes/:id/banner` | Admin | Upload de banner |

### Episódios

| Método | Endpoint | Auth | Descrição |
|---|---|---|---|
| `GET` | `/api/animes/:animeId/episodes` | Pública | Listar episódios publicados |
| `GET` | `/api/animes/:animeId/episodes/paged` | Pública | Listar episódios (paginado, inclui rascunhos — usado pelo admin) |
| `GET` | `/api/animes/:animeId/episodes/:id` | Pública | Buscar episódio por ID |
| `GET` | `/api/animes/:animeId/episodes/:id/subtitles` | Pública | Listar faixas de legenda extraídas (`[{ language, label, url }]`) |
| `POST` | `/api/animes/:animeId/episodes` | Admin | Criar episódio |
| `PUT` | `/api/animes/:animeId/episodes/:id` | Admin | Atualizar episódio |
| `DELETE` | `/api/animes/:animeId/episodes/:id` | Admin | Deletar episódio |
| `POST` | `/api/animes/:animeId/episodes/:id/thumbnail` | Admin | Upload da thumbnail |
| `POST` | `/api/animes/:animeId/episodes/:id/video` | Admin | Upload do vídeo (multipart, campo `file`) |

### Admin

| Método | Endpoint | Auth | Descrição |
|---|---|---|---|
| `GET` | `/api/admin/episodes` | Admin | Listar todos os episódios (paginado, mais recentes primeiro) |

### Upload de vídeo (multipart, fluxo atual)

O vídeo é enviado ao backend como multipart (`POST /api/animes/:animeId/episodes/:id/video`, campo `file`, limite de 2 GB) e salvo no storage configurado. O episódio é marcado como `READY` ao final do upload e as legendas embutidas são extraídas para WebVTT (se o ffmpeg estiver disponível).

### Upload de vídeo via Cloudinary (legado, não usado pelo frontend)

Os endpoints abaixo existem por compatibilidade, mas o frontend não os usa mais desde que o upload passou a ser multipart. O fluxo antigo era browser → Cloudinary direto, com o backend apenas assinando e confirmando.

| Método | Endpoint | Auth | Descrição |
|---|---|---|---|
| `POST` | `/api/animes/:animeId/episodes/:id/video-signature` | Admin | Gera assinatura para upload direto ao Cloudinary |
| `POST` | `/api/animes/:animeId/episodes/:id/video-confirm` | Admin | Confirma o upload e marca o episódio como READY |

**Fluxo antigo (legado):**
1. Frontend chama `video-signature` → recebe `{signature, timestamp, apiKey, cloudName, publicId}`
2. Cloudinary Upload Widget envia o arquivo diretamente para o Cloudinary com esses dados
3. Frontend chama `video-confirm` com o `publicId` retornado pelo Cloudinary
4. Backend salva o `publicId` no episódio e marca o status como `READY`

### Streaming de vídeo

| Método | Endpoint | Auth | Descrição |
|---|---|---|---|
| `GET` | `/api/videos/stream/:episodeId` | Autenticada | Transmitir vídeo com suporte a range requests |

O streaming suporta o header `Range` para operações de seek. Retorna `206 Partial Content` para range requests e `200 OK` para downloads completos. O vídeo é transmitido em streaming sem carregar o arquivo inteiro em memória.

A contagem de visualizações (`views`) soma **1 por início de reprodução** — só quando o range pedido começa no byte 0. Cada chunk/seek pedido pelo navegador não soma uma view (antes disso, 1 play contava dezenas de views).

### Legendas

| Método | Endpoint | Auth | Descrição |
|---|---|---|---|
| `GET` | `/api/animes/:animeId/episodes/:id/subtitles` | Pública | Listar faixas de legenda (`[{ language, label, url }]`) |
| `GET` | `/subtitles/:episodeId/:arquivo.vtt` | Pública | Servir o arquivo WebVTT |

Na hora do upload do vídeo, o `SubtitleService` usa `ffprobe` para listar os streams de legenda embutidos (ex.: MKV) e `ffmpeg` para converter cada um para WebVTT em `<base-path>/subtitles/<episodeId>/`. Os navegadores não expõem legendas embutidas no container — sem essa extração o player não teria como oferecê-las.

- Legendas bitmap (PGS) não são extraídas (não há conversão para texto).
- Se o ffmpeg não estiver instalado ou a extração falhar, só um warning é logado — o upload continua e o episódio fica `READY`, só sem legendas.
- O episódio precisa ser upado de novo para ganhar legendas; a extração não é retroativa. Ao trocar o vídeo, as legendas antigas são apagadas; ao deletar o episódio, os `.vtt` vão junto.

### Imagens estáticas

Capas, banners e thumbnails ficam em `<base-path>/images/` e são servidos diretamente pelo backend em `/images/**` (público, sem autenticação), via `WebConfig`. O banco guarda o caminho relativo (`images/xxx.jpg`) e o frontend resolve a URL a partir dele.

### Funcionalidades do usuário

| Método | Endpoint | Auth | Descrição |
|---|---|---|---|
| `GET` | `/api/favorites` | Autenticada | Listar favoritos (paginado) |
| `POST` | `/api/favorites/:animeId` | Autenticada | Adicionar aos favoritos |
| `DELETE` | `/api/favorites/:animeId` | Autenticada | Remover dos favoritos |
| `GET` | `/api/favorites/:animeId/check` | Autenticada | Verificar se está favoritado |
| `POST` | `/api/history` | Autenticada | Salvar progresso de exibição |
| `GET` | `/api/history` | Autenticada | Consultar histórico (paginado) |

### Health check

| Método | Endpoint | Descrição |
|---|---|---|
| `GET` | `/actuator/health` | Status da aplicação |

## Autenticação

Requisições autenticadas exigem um token `Bearer` no header `Authorization`:

```
Authorization: Bearer <token>
```

Os tokens expiram após 24 horas. Não há mecanismo de refresh token — o usuário precisa autenticar novamente após a expiração.

## Rate limiting

Os endpoints de login e cadastro (`/api/auth/**`) são limitados a 10 requisições por minuto por endereço IP. Exceder esse limite retorna HTTP `429 Too Many Requests`.

Em deployments com múltiplas instâncias, substitua o `ConcurrentHashMap` em memória do `RateLimitFilter` por um armazenamento distribuído como Redis com a integração do Bucket4j.

## Armazenamento de arquivos

A API suporta dois backends de armazenamento, configurados via `STORAGE_TYPE`:

### Local (`STORAGE_TYPE=local`, padrão)

Arquivos ficam no servidor sob `STORAGE_LOCAL_PATH`:

```
uploads/
├── images/    # Capas, banners e thumbnails (servidos em /images/**)
├── videos/    # Arquivos de vídeo dos episódios (via /api/videos/stream/:id)
└── subtitles/ # Legendas WebVTT extraídas (servidas em /subtitles/**)
```

É o modo usado no ambiente local (Termux) e o único sem custo. **Atenção:** em plataformas efêmeras como o Render, os arquivos são perdidos a cada redeploy — o local só é seguro onde o disco persiste.

### Cloudinary (`STORAGE_TYPE=cloudinary`)

Armazenamento CDN externo. Arquivos ficam organizados em:

```
darkjam/
├── images/   # Capas, banners e thumbnails
└── videos/   # Arquivos de vídeo dos episódios
```

As URLs públicas do Cloudinary são retornadas diretamente nos responses da API (campos `coverImageUrl`, `bannerImageUrl`, `thumbnailUrl`). O frontend usa essas URLs diretamente — sem passar pelo backend para servir imagens.

Para configurar no Cloudinary:
1. Crie uma conta em [cloudinary.com](https://cloudinary.com) (plano gratuito inclui 25GB, mas o limite de upload por arquivo é 100MB)
2. Acesse **Settings → Access Keys** e gere um par de chaves
3. Configure as três variáveis de ambiente (`CLOUD_NAME`, `API_KEY`, `API_SECRET`)

> **Importante:** `CLOUDINARY_API_SECRET` e `CLOUDINARY_API_KEY` são campos diferentes. Verifique os valores com atenção ao configurar — são exibidos lado a lado no painel do Cloudinary.

Formatos de vídeo testados: `mp4`, `mkv`, `avi`, `webm` — o que vale na prática é o navegador conseguir reproduzir o container/codec (MKV funciona no Chrome, por exemplo). Upload multipart limitado a 2 GB (`spring.servlet.multipart`).

## Decisões de arquitetura

**Upload de vídeo por multipart através do backend** — o vídeo é enviado ao backend (limite de 2 GB) e salvo no storage configurado; o episódio é marcado `READY` ao final. O fluxo antigo de upload direto ao Cloudinary (`video-signature`/`video-confirm`) ficou legado: ele evita que o servidor receba o binário, mas exige conta no Cloudinary e o plano gratuito limita cada arquivo a 100 MB — inviável para episódios longos. Ver `REDESIGN.md` para o desenho de custo zero e os passos futuros.

**Streaming sem buffer** — o `VideoService` transmite o vídeo via `InputStream.transferTo()` diretamente para o `OutputStream` da resposta, sem carregar o arquivo inteiro em memória. Suporta arquivos de qualquer tamanho. O endpoint usa `StreamingResponseBody` (assíncrono); despachos `ASYNC` são liberados no `SecurityConfig`, porque o despacho de conclusão re-roda a cadeia de segurança sem o contexto JWT — sem isso, cada play poluía o log com `AccessDeniedException` depois da resposta já enviada.

**`@Formula` para contagem de episódios** — em vez de carregar a lista completa de episódios para contar (`getEpisodes().size()`), um campo `@Formula` executa uma subquery SQL diretamente. Isso elimina o N+1 query problem nas listagens de animes.

**Legendas extraídas para WebVTT** — navegadores não expõem as legendas embutidas no MKV, então o `SubtitleService` extrai cada faixa com ffmpeg na hora do upload e serve os `.vtt` como arquivos estáticos. A extração nunca derruba o upload.

**JOIN FETCH para evitar LazyInitializationException** — `EpisodeRepository.findByIdWithAnime()` e `WatchHistoryRepository.findByUserIdWithEpisodeAndAnime()` carregam as associações em uma única query, evitando erros ao acessar `episode.getAnime().getTitle()` fora de sessão JPA ativa.

**Exclusão de arquivos no storage ao deletar** — `AnimeService.delete()` e `EpisodeService.delete()` apagam os arquivos do storage (imagens, vídeos e legendas) antes de remover o registro, para não deixar órfãos ocupando espaço.

## Executando os testes

```bash
# Todos os testes
mvn test

# Classe específica
mvn test -Dtest=AnimeServiceTest
```

Os testes utilizam banco H2 em memória com o Flyway desabilitado. O perfil está configurado em `src/test/resources/application-test.yml`. São 45 testes (controllers + services). O CI (`.github/workflows/backend-tests.yml`) roda `mvn test` em todo push/PR para a `main`.

## Estrutura do projeto

```
src/main/java/com/animeapi/
├── config/          # Configuração de segurança, storage e beans
│   ├── SecurityConfig.java
│   ├── StorageConfig.java
│   └── WebConfig.java            # Handlers /images/** e /subtitles/**
├── controller/      # Controllers REST
│   ├── AdminEpisodeController.java  # GET /api/admin/episodes
│   ├── EpisodeController.java      # Episódios, upload, legendas
│   ├── VideoController.java        # GET /api/videos/stream/:episodeId
│   └── ...
├── dto/
│   ├── request/     # Objetos de entrada com validação
│   └── response/    # Objetos de saída
├── exception/       # Exceções customizadas e handler global
├── model/           # Entidades JPA (inclui SubtitleTrack)
├── repository/      # Repositórios Spring Data
├── security/        # Filtro JWT, serviço JWT, rate limiting
└── service/         # Regras de negócio
    ├── StorageService.java           # Interface de storage
    ├── LocalStorageService.java      # Implementação local
    ├── CloudinaryStorageService.java # Implementação Cloudinary
    ├── SubtitleService.java          # Extração de legendas (ffprobe/ffmpeg)
    ├── VideoService.java             # Streaming + contagem de views
    └── ...
```

## Deploy (Render)

1. Conecte o repositório ao Render como **Web Service**
2. Configure o **Build Command**: `mvn clean package -DskipTests`
3. Configure o **Start Command**: `java -jar target/anime-api-1.0.0.jar`
4. Adicione as variáveis de ambiente em **Environment**:
   - `DB_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` — conexão com o banco (ex: Railway MySQL)
   - `JWT_SECRET` — string aleatória longa
   - `STORAGE_TYPE=local` (padrão) ou `cloudinary` — com `local`, os arquivos se perdem a cada redeploy
   - Se `STORAGE_TYPE=cloudinary`: `CLOUDINARY_CLOUD_NAME`, `CLOUDINARY_API_KEY`, `CLOUDINARY_API_SECRET`
5. Faça o deploy

> Não há `mvnw` (Maven Wrapper) neste repositório — use o `mvn` instalado no ambiente.
