# Contributing to netmon

Contributions, bug reports, and router adapter PRs are very welcome!

## Local Development

1. Start PostgreSQL 16:
   ```bash
   docker run -d --name netmon-pg \
     -e POSTGRES_USER=netmon -e POSTGRES_PASSWORD=netmon -e POSTGRES_DB=netmon \
     -p 5432:5432 postgres:16
   ```
2. Run the test suite:
   ```bash
   mvn test
   ```
3. Run the app locally:
   ```bash
   cp .env.example .env
   set -a && source .env && set +a
   mvn spring-boot:run
   ```

## Adding a New Router Adapter

`RouterDeviceService` currently supports Linksys JNAP, generic JSON APIs, SNMPv2c, and local ARP fallback. To add native support for another router (e.g., UniFi, OpenWrt, Asus, MikroTik, TP-Link):
1. Add typed configuration fields under `NetmonProperties.Router` and document them in `.env.example` and `docker-compose.yml`.
2. Add a pure static parser method in `RouterDeviceService` (or a dedicated adapter class) returning `List<DeviceTraffic>`.
3. Add unit tests using sanitized RFC 5342 MAC addresses (`00:00:5E:00:53:xx`) and RFC 5737 / private IPs — never commit real credentials or personal hardware MACs.

## Pull Request Checklist
- Keep changes focused and well-tested (`mvn test` passes).
- Never commit `.env` or real secrets/tokens.
- Update `README.md` if adding endpoints, metrics, or configuration properties.
