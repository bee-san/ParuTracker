# syntax=docker/dockerfile:1.12

ARG GO_IMAGE=golang:1.26.5-alpine3.23@sha256:622e56dbc11a8cfe87cafa2331e9a201877271cbff918af53d3be315f3da88cc
ARG RUNTIME_IMAGE=alpine:3.23@sha256:fd791d74b68913cbb027c6546007b3f0d3bc45125f797758156952bc2d6daf40

FROM --platform=$BUILDPLATFORM ${GO_IMAGE} AS build

ARG TARGETOS
ARG TARGETARCH
ARG VERSION=dev
WORKDIR /src/server

COPY server/go.mod server/go.sum ./
COPY server/vendor ./vendor

COPY server/ ./
RUN --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH \
    go build -mod=vendor -trimpath -ldflags="-s -w -X main.version=${VERSION}" \
    -o /out/parutracker ./cmd/parutracker

FROM ${RUNTIME_IMAGE}

ARG VERSION=dev
ARG VCS_REF=unknown

RUN apk add --no-cache \
        ca-certificates=20260611-r0 \
        postgresql17-client=17.10-r0 \
        tzdata=2026c-r0 \
    && addgroup -S -g 10001 parutracker \
    && adduser -S -D -H -u 10001 -G parutracker parutracker \
    && install -d -m 0700 -o parutracker -g parutracker \
        /var/lib/parutracker/exports

WORKDIR /app
COPY --from=build --chown=10001:10001 /out/parutracker /app/parutracker
COPY --chown=10001:10001 server/db/migrations /app/migrations

LABEL org.opencontainers.image.title="ParuTracker server" \
      org.opencontainers.image.description="Self-hosted ParuTracker API" \
      org.opencontainers.image.source="https://github.com/bee-san/ParuTracker" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${VCS_REF}" \
      org.opencontainers.image.licenses="AGPL-3.0-or-later"

USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["/app/parutracker"]
CMD ["serve"]
