# REDESIGN — anime-api com custo zero

> Documento de desenho simplificado para a retomada do projeto.
> Objetivo: o backend **nunca** receber nem retransmitir bytes de vídeo.
> Todo byte de vídeo trafega apenas entre o navegador do usuário e o
> storage/CDN. O backend vira apenas **orquestrador**: autentica, assina,
> confirma e serve metadados.

---

## 1. O problema do desenho atual

Hoje o fluxo de playback é um **proxy triplo**:

```
navegador (Vercel) → backend (Render) → Cloudinary → backend → navegador
```

Consequências:

- **Banda dupla**: cada byte de vídeo é baixado do Cloudinary pelo backend
  e retransmitido ao usuário. O backend paga (em tempo de CPU, memória e
  banda de saída) por tráfego que não precisaria existir.
- **O backend vira gargalo**: o plano gratuito do Render tem pouca memória
  e dorme/tem limites de banda — um único vídeo em HD pode derrubar a API
  ou estourar o tempo de resposta. Uploads grandes pelo backend correm
  risco de OOM e timeout.
- **Seek frágil**: o suporte a `Range` é implementado na mão no backend
  (parse do header + `InputStream.skip()`), quando o CDN já faz isso de
  graça e corretamente.
- **Custo de armazenamento órfão**: vídeos e imagens que não são mais
  referenciados pelo banco continuam ocupando espaço no Cloudinary.

O upload já está no caminho certo (browser → Cloudinary direto, com
assinatura do backend). O playback é o que falta migrar para o mesmo
modelo.

---

## 2. O desenho novo (custo zero)

### 2.1 Playback direto via URL assinada do storage/CDN

```
navegador (Vercel) → Cloudinary CDN (URL assinada) → vídeo
backend (Render)   → só metadados: GET /api/animes/:id/episodes/:id
```

Como funciona:

1. O frontend pede os dados do episódio ao backend (como já faz hoje).
2. O backend devolve, junto com os metadados, a **URL de playback**:
   - com `STORAGE_TYPE=cloudinary`: a URL pública do Cloudinary
     (`https://res.cloudinary.com/<cloud>/video/upload/...`) — ou, se o
     vídeo não for público, uma **URL assinada** gerada com o `api_secret`
     e com expiração curta (ex.: 1h), para que só quem está autenticado e
     recebeu a URL consiga assistir;
   - com `STORAGE_TYPE=local` (dev): a URL continua sendo servida pelo
     backend, que é aceitável em desenvolvimento.
3. O player do frontend (`<video src="...">`) aponta **direto** para essa
   URL. O navegador negocia `Range`, seek e buffer com o CDN — sem tocar
   no backend.

O que isso exige no código:

- `EpisodeResponse` (ou `toResponse` do episódio) passa a incluir um campo
  `videoUrl`, resolvido via `storageService.getUrl(...)` (já existe e já
  é usado para capa/banner).
- Para URLs assinadas no Cloudinary, adicionar um método no
  `CloudinaryStorageService` que gera a URL com `sign_url=true` e
  `expires_at` — o SDK do Cloudinary já suporta isso; é só configuração,
  sem nova dependência.
- O endpoint `GET /api/videos/stream/:episodeId` (`VideoService.streamVideo`)
  vira **legado**: manter por compatibilidade durante a transição do
  frontend e depois remover, junto com o `parseRange`/`skipFully` que
  existem só para ele.

### 2.2 Upload direto browser → storage com assinatura do backend (fluxo único)

Este fluxo **já existe** e não muda de forma — só ganha as correções de
segurança aplicadas nesta retomada:

```
1. frontend → POST /video-signature  (backend assina; NÃO apaga o vídeo antigo)
2. frontend → POST direto ao Cloudinary com a assinatura (o binário não passa pelo backend)
3. frontend → POST /video-confirm    (backend VALIDA que o arquivo existe
                                      via storageService.exists() e SÓ ENTÃO
                                      apaga o vídeo antigo e marca READY)
```

Regras que passam a valer (já implementadas em `VideoService`):

- o vídeo antigo só é apagado **depois** que o novo foi confirmado;
- `confirmUpload` rejeita `publicId` que não existe no storage;
- `generateUploadSignature` não destrói nada — se o upload for
  abandonado, o episódio continua com o vídeo antigo.

### 2.3 O que sai

| Sai | Por quê |
|---|---|
| Retransmissão de vídeo no backend (`VideoService.streamVideo`, parse de `Range`, `skip`) | O CDN faz isso melhor, de graça, e sem gastar banda do Render |
| `VideoStatusUpdater` (código morto) | Sem chamador; o fluxo de confirmação já vive em `VideoService.confirmUpload` |
| Dependência MapStruct | Não há mappers; o mapeamento é manual (`toResponse`) |
| `HEALTHCHECK` com `curl` no Dockerfile | A imagem JRE não garante `curl`; o health check é da plataforma (`/actuator/health`) |

### 2.4 O que fica

- API REST + JWT + rate limiting (Bucket4j) + cache (Caffeine) — sem mudanças.
- MySQL + Flyway — sem mudanças.
- Upload de imagens (capa/banner/thumbnail) pelo backend — arquivos
  pequenos, sem risco de OOM; pode migrar para upload direto depois, se
  fizer sentido.
- `StorageService` com as duas implementações (`local` e `cloudinary`) —
  o `local` continua útil para desenvolvimento sem conta no Cloudinary.
- Exclusão de arquivos no storage ao deletar um anime (agora implementada
  em `AnimeService.delete`) — sem ela, cada delete deixava órfãos pagos
  no Cloudinary.

---

## 3. Estimativa honesta de custo: $0

O desenho acima cabe nos planos gratuitos dos provedores **enquanto o
uso ficar dentro dos limites deles**. Os limites mudam com o tempo — os
valores abaixo são os conhecidos no momento da escrita; onde não há
certeza, está marcado **"a confirmar na página do provedor"**.

| Provedor | Plano gratuito (conhecido) | Limitação que importa aqui |
|---|---|---|
| **Render** (backend) | Instância free | Dorme após inatividade; pouca RAM/CPU; banda de saída limitada — **a confirmar na página do provedor**. Com playback direto, o backend só serve JSON, então o free aguenta bem mais. |
| **Cloudinary** | 25 GB de armazenamento | **Limite de 100 MB por arquivo no upload** (plano free). Vídeos de episódio longos em boa qualidade passam fácil disso. |
| **Vercel** (frontend) | Plano hobby | Suficiente para o frontend estático — **a confirmar na página do provedor**. |
| **Banco MySQL** | Depende do provedor (ex.: Railway) | O banco guarda só metadados (títulos, URLs, usuários) — volume mínimo. Limites do plano free do provedor escolhido — **a confirmar na página do provedor**. |

### 3.1 O gargalo real: 100 MB por arquivo no Cloudinary free

Um episódio de anime em 720p pode ter de 200 MB a 1 GB. Com o limite de
100 MB por arquivo do plano gratuito, as opções são:

1. **Comprimir antes de subir** — re-encode para bitrate menor
   (ex.: 720p a ~1 Mbps fica perto de 100 MB por ~13 min). Dá trabalho
   e perde qualidade, mas é a única forma de caber episódio longo no
   free. Ferramentas: HandBrake/FFmpeg local, antes do upload.
2. **Dividir o episódio em partes** — subir em pedaços de < 100 MB e
   reproduzir como playlist no frontend. Funciona, mas complica o
   player e o modelo de dados.
3. **Aceitar só vídeos curtos** — episódios curtos, trailers, clipes.
   Simples, mas limita o catálogo.
4. **Links externos** — em vez de hospedar o vídeo, guardar apenas a
   URL de um vídeo já hospedado em outro lugar (ex.: YouTube) e
   reproduzir via embed. Custo zero de storage, mas depende de
   terceiros e foge do propósito de "streaming próprio".
5. **Pagar** — o primeiro plano pago do Cloudinary remove/eleva o
   limite por arquivo. Só vale a pena se o projeto tiver uso real;
   enquanto for hobby, as opções acima são o caminho.

### 3.2 O que NÃO custa nada neste desenho

- Banda de vídeo: sai do CDN do Cloudinary, não do Render.
- Seek/buffer: o CDN responde `Range` nativamente.
- Concorrência de espectadores: o backend não vê o tráfego de vídeo.

### 3.3 O que ainda pode gerar custo (e como evitar)

- **Armazenamento órfão**: cada upload abandonado ou anime deletado sem
  limpar o storage vira GB pago. Mitigado por `AnimeService.delete`
  (limpa capa, banner, vídeos e thumbnails) e pelo `confirmUpload`
  (só apaga o antigo após validar o novo).
- **Banco**: se o provedor free do MySQL tiver limite de linhas/GB,
  o volume é pequeno (só metadados), mas vale monitorar.
- **Cold start do Render free**: a primeira requisição após inatividade
  demora — é incômodo, não custo.

---

## 4. Passos de migração (ordem sugerida)

1. ✅ Correções desta retomada (storage limpo no delete, `confirmUpload`
   validado, `Range`/`skip` corrigidos, whitelist de `sortBy`,
   MapStruct removido, `VideoStatusUpdater` removido, Dockerfile sem
   `curl`, `.env.example`, `.gitignore`, `LICENSE`).
2. Adicionar `videoUrl` na resposta do episódio (URL pública ou assinada
   do Cloudinary) — backend.
3. Frontend (`darkJAM`): apontar o player para `videoUrl` em vez de
   `/api/videos/stream/:episodeId`.
4. Remover `VideoService.streamVideo` e o endpoint de streaming quando
   o frontend não depender mais dele.
5. (Opcional) Upload direto também para capa/banner/thumbnail, para o
   backend nunca receber binário nenhum.
6. Decidir a política para vídeos > 100 MB (seção 3.1) antes de popular
   o catálogo com episódios longos.

---

## 5. Decisões registradas

- **Backend nunca retransmite vídeo.** Se um dia for preciso controle
  de acesso fino (ex.: só assinantes veem certo episódio), a resposta
  é URL assinada com expiração curta — nunca proxy.
- **Storage local é só para dev.** Em produção, `STORAGE_TYPE=cloudinary`.
  Arquivos locais se perdem a cada redeploy no Render.
- **Sem novos provedores pagos** enquanto o projeto for hobby. Se um
  limite gratuito estourar, a primeira resposta é reduzir o uso
  (comprimir, encurtar, link externo) — não assinar plano.
