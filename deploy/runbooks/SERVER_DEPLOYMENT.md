# Server deployment

This deployment runs the API, worker, PostgreSQL, Redis and the three web clients
with Docker Compose. PostgreSQL and Redis are only reachable from the Compose
network. The API is also bound to server loopback for diagnostics.

## Endpoints

- Public memorial site: port `80`
- Institution console: port `8081`
- Operations console: port `8082`
- API diagnostics on the server: `127.0.0.1:8080`

All web clients proxy `/api/` and `/actuator/` to the API container.

## Deploy

Store secrets outside the release directory, with mode `600`, then run:

```sh
docker compose \
  --env-file /opt/itsheaven/shared/.env \
  -f compose.production.yaml \
  up -d --build
```

Verify the deployment:

```sh
docker compose \
  --env-file /opt/itsheaven/shared/.env \
  -f compose.production.yaml \
  ps
curl --fail http://127.0.0.1/actuator/health
```

Do not delete named volumes during routine deployment or rollback.

## Native fallback

When the host cannot reliably reach a container registry, use the checked-in
systemd units and Nginx configuration under `deploy/systemd` and `deploy/nginx`.
The service environment remains `/opt/itsheaven/shared/.env`, and the active
release remains the `/opt/itsheaven/current` symlink. Build both JARs with Java
21 and Maven, copy the prebuilt web `dist` directories into the release, install
the unit files and Nginx configuration, then validate the API health endpoint
before exposing traffic.

## Production readiness

Before a public WeChat release, configure a domain with HTTPS, a real WeChat
AppID and secret, and a production object-storage provider. Replace the local
login and storage modes in the shared environment file at that time.
