# Security Policy

## Deployment Model

`netmon` is designed to run on a **trusted local network (LAN)** or behind an authenticated reverse proxy / VPN. It intentionally does not include built-in user authentication and exposes diagnostic trigger endpoints (`POST /api/throughput/run`, `POST /api/alerts/test`, `GET /api/traceroute`) as well as LAN topology (`/api/devices`, `/api/router/wan`).

- Do **not** expose port `8099` directly to the public internet.
- Never commit `.env` files containing router passwords, Telegram tokens, or webhook URLs.
- Change the default `POSTGRES_PASSWORD=netmon` when deploying to an always-on host.

## Reporting a Vulnerability

If you discover a security vulnerability, please open a private security advisory on GitHub or report it directly to the maintainer rather than posting exploit details publicly.
