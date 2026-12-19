# The app as one image: build the UI and the uberjar, then run the jar.
# docker compose builds this for the `app` service (see docker-compose.yml).
# Base images come from Amazon's public mirror of Docker's official images,
# the same images as on Docker Hub, so builds don't depend on Docker Hub's
# sign-in service, which has turned CI's pulls away with 401s.

# Node for the UI build: the current LTS from the official image, since
# Debian bookworm's own nodejs package is Node 18, which reached end of life
# in April 2025. Only node and npm are copied over.
FROM public.ecr.aws/docker/library/node:26-bookworm-slim AS node

FROM public.ecr.aws/docker/library/clojure:temurin-21-tools-deps-bookworm AS build
COPY --from=node /usr/local/bin/node /usr/local/bin/node
COPY --from=node /usr/local/lib/node_modules /usr/local/lib/node_modules
# Node 26 needs libatomic, which the Clojure image doesn't have.
RUN apt-get update \
 && apt-get install -y --no-install-recommends libatomic1 \
 && rm -rf /var/lib/apt/lists/* \
 && ln -s ../lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm \
 && ln -s ../lib/node_modules/npm/bin/npx-cli.js /usr/local/bin/npx \
 && node --version && npm --version
WORKDIR /src
# Dependencies first, so they cache between code changes (and, in CI, in
# GitHub's build cache, so Maven Central isn't asked for them on every run).
COPY package.json package-lock.json ./
RUN npm ci
COPY deps.edn ./
RUN clojure -P && clojure -P -T:build
COPY . .
RUN npx shadow-cljs release app
RUN clojure -T:build uber

FROM public.ecr.aws/docker/library/eclipse-temurin:21-jre
# Its own user, not root. /data is for what has to outlive the container
# (the accounts file, the agents' folder); mount storage there. See docs/deploy.md.
RUN useradd --system --uid 10001 --home-dir /app gensymbiosis \
 && mkdir -p /data && chown gensymbiosis /data
WORKDIR /app
COPY --from=build /src/target/gensymbiosis.jar .
# Inside a container 0.0.0.0 is the only way in; whatever is in front of it
# (a port mapping, a load balancer) decides who can reach it.
ENV GENSYMBIOSIS_HOST=0.0.0.0 \
    PORT=8080 \
    GENSYMBIOSIS_LOG_FORMAT=json \
    GENSYMBIOSIS_ACCOUNTS_FILE=/data/accounts.edn \
    GENSYMBIOSIS_AGENTS_DIR=/data/agents \
    GENSYMBIOSIS_PROFILES_DIR=/data/profiles
USER 10001
EXPOSE 8080
# GET /health answers 200 once the server is up. bash's /dev/tcp, because
# the image has no curl to count on.
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=3 \
  CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/${PORT} && printf "GET /health HTTP/1.0\r\nHost: localhost\r\n\r\n" >&3 && head -n 1 <&3 | grep -q " 200 "'
# Exec form, so java gets SIGTERM and the shutdown hook closes the server.
CMD ["java", "-Djava.net.preferIPv4Stack=true", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "gensymbiosis.jar"]
