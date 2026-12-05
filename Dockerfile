# ─── Stage 1: Build ───────────────────────────────────────────────────────────
FROM maven:3.9.6-eclipse-temurin-17 AS build

WORKDIR /app

# Copia o pom.xml e baixa as dependências (cache layer separada)
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Copia o código fonte e compila
COPY src ./src
RUN mvn clean package -DskipTests -B

# ─── Stage 2: Runtime ─────────────────────────────────────────────────────────
FROM eclipse-temurin:17-jre-jammy

WORKDIR /app

# Cria usuário não-root por segurança
RUN addgroup --system appgroup && adduser --system --ingroup appgroup appuser

# Cria diretório de uploads com permissões corretas
RUN mkdir -p /app/uploads/videos /app/uploads/images \
    && chown -R appuser:appgroup /app

# Copia o JAR gerado no stage de build
COPY --from=build /app/target/*.jar app.jar

USER appuser

# Variáveis de ambiente com valores padrão
ENV JAVA_OPTS="-Xms256m -Xmx512m" \
    SERVER_PORT=8080 \
    STORAGE_LOCAL_PATH=/app/uploads

EXPOSE 8080

# Sem HEALTHCHECK aqui de propósito: a imagem eclipse-temurin:17-jre-jammy
# não garante curl nem wget instalados, então um HEALTHCHECK com curl
# falharia sempre e marcaria o container como unhealthy. O health check
# deve ser feito pela plataforma de deploy (ex.: Render) em
# GET /actuator/health — o endpoint já está exposto (ver application.yml).

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]