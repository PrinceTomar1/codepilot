# --- Build stage -------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build

# Cache dependencies separately from source changes.
COPY pom.xml .
RUN mvn -q -B dependency:go-offline

COPY src ./src
RUN mvn -q -B clean package -DskipTests \
    # Unpack into the plain-jar layout (app jar + lib/) that class data sharing needs: a CDS
    # archive can't map classes out of the nested jars inside a Spring Boot fat jar.
    && java -Djarmode=tools -jar target/codepilot-backend.jar extract --destination /build/app

# --- Runtime stage -------------------------------------------------------------
FROM eclipse-temurin:21-jre-jammy
WORKDIR /app

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

RUN useradd --system --create-home --shell /usr/sbin/nologin appuser
COPY --from=build /build/app /app

# Class data sharing (CDS) training run: start the application context once and record every
# class it loads into /app/app.jsa, so real startups map those classes from the archive instead
# of loading and verifying them again. On a throttled free-tier CPU this cuts startup by more
# than half (measured: ~60-115 s -> ~15-35 s on one CPU). It runs in this stage so the archive
# matches the exact JVM that uses it. No database exists at build time, so the run skips what
# needs one: Flyway, Hibernate's JDBC metadata lookups, and the pool's initial connection.
# The dump occasionally crashes the JVM (an intermittent HotSpot SIGSEGV in
# InstanceKlass::can_be_verified_at_dumptime, seen once in Render's builder), so it is retried, and
# if it never succeeds the image ships without the archive: startup is then slower, but a deploy
# never fails because of it.
RUN for attempt in 1 2 3; do \
        java -XX:ArchiveClassesAtExit=/app/app.jsa -Xlog:cds=off -Xlog:cds+dynamic=off \
            -XX:+UseSerialGC -XX:TieredStopAtLevel=1 \
            -Dspring.context.exit=onRefresh \
            -Dspring.flyway.enabled=false \
            -Dspring.datasource.url=jdbc:postgresql://127.0.0.1:1/none \
            -Dspring.datasource.hikari.initialization-fail-timeout=-1 \
            -Dspring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false \
            -Dspring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect \
            -jar /app/codepilot-backend.jar > /tmp/cds-training.log 2>&1 \
        && test -s /app/app.jsa && echo "CDS archive created (attempt $attempt)" && break; \
        echo "CDS training run failed (attempt $attempt):"; tail -n 20 /tmp/cds-training.log; \
        rm -f /app/app.jsa /app/hs_err_pid*.log /app/core*; \
    done; \
    rm -f /tmp/cds-training.log; \
    test -s /app/app.jsa || echo "WARNING: building without a CDS archive; the app will start more slowly"

RUN chown -R appuser:appuser /app
USER appuser

EXPOSE 8080

HEALTHCHECK --interval=10s --timeout=5s --start-period=30s --retries=6 \
    CMD curl -f http://localhost:${PORT:-8080}/actuator/health || exit 1

ENV JAVA_OPTS=""
# -Dserver.port takes precedence over application.yml's server.port -- so on platforms like
# Railway that assign a dynamic port via $PORT, the app actually binds to it instead of always
# using the SERVER_PORT-driven default of 8080. If the CDS archive can't be used (e.g. a JVM
# flag that changes its layout), the JVM logs a warning and starts normally without it.
ENTRYPOINT ["sh", "-c", "java -XX:SharedArchiveFile=/app/app.jsa $JAVA_OPTS -Dserver.port=${PORT:-8080} -jar /app/codepilot-backend.jar"]
