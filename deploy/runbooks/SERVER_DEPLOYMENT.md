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

## Production readiness

Before a public WeChat release, configure a domain with HTTPS, a real WeChat
AppID and secret, and a production object-storage provider. Replace the local
login and storage modes in the shared environment file at that time.
