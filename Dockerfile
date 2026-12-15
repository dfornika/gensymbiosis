# The app as one image: build the UI and the uberjar, then run the jar.
# docker compose builds this for the `app` service (see docker-compose.yml).

FROM clojure:temurin-21-tools-deps-bookworm AS build
RUN apt-get update \
 && apt-get install -y --no-install-recommends nodejs npm \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /src
# Dependencies first, so they cache between code changes.
COPY gensymbiosis-ui/package.json gensymbiosis-ui/package-lock.json gensymbiosis-ui/
RUN cd gensymbiosis-ui && npm ci
COPY gensymbiosis-api/deps.edn gensymbiosis-api/
RUN cd gensymbiosis-api && clojure -P && clojure -P -T:build
COPY . .
RUN cd gensymbiosis-ui && npx shadow-cljs release app
RUN cd gensymbiosis-api && clojure -T:build uber

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/gensymbiosis-api/target/gensymbiosis.jar .
EXPOSE 8080
CMD ["java", "-Djava.net.preferIPv4Stack=true", "-jar", "gensymbiosis.jar"]
