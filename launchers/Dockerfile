FROM eclipse-temurin:25.0.5.1_2-jre-alpine-3.24

RUN apk -U upgrade --no-cache

ARG RUNTIME
ENV RUNTIME=${RUNTIME}

WORKDIR /app

COPY ${RUNTIME}/build/distributions/${RUNTIME}-*.tar /app/

RUN tar --strip-components=1 -xf ${RUNTIME}-*.tar && rm ${RUNTIME}-*.tar

# 8181 and /api are the EDC defaults, for deployments that don't configure the default api
HEALTHCHECK --interval=10s --timeout=5s --start-period=60s --retries=5 \
    CMD wget -q -O /dev/null "http://localhost:${WEB_HTTP_PORT:-8181}${WEB_HTTP_PATH:-/api}/check/health" || exit 1

# numeric, so that Kubernetes can verify runAsNonRoot
USER 10001:0

ENTRYPOINT /app/bin/${RUNTIME}
