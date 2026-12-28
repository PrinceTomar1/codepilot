# Deploying CodePilot on one free VM

The live demo runs on a single **Oracle Cloud "Always Free" Ampere A1 VM** (arm64, up to 4 OCPU /
24 GB RAM, free with no time limit). It's always on, so there are no cold starts and no
instance-hour budget. Everything runs in Docker:

```
Internet ──443──▶ Caddy (deploy/edge)  automatic Let's Encrypt HTTPS, routes by hostname
                    │  "edge" Docker network
                    ├─ /api/*, /actuator/health, /swagger-ui ─▶ backend (Spring Boot)
                    └─ everything else ─────────────────────▶ frontend (nginx, static SPA)
          backend ─▶ ai-service (FastAPI) ─▶ Postgres + pgvector
          backend ─▶ Redis                    (none of these are reachable from outside)
```

The same host also serves other apps (e.g. CareerOS's API) behind the same Caddy.

## 1. Create the VM (Oracle Cloud console)

1. Sign up at <https://www.oracle.com/cloud/free/>. Pick your home region carefully, because it
   can't be changed later and Always Free A1 capacity varies by region.
2. **Compute → Instances → Create instance**
   - Image: **Canonical Ubuntu 24.04** (aarch64)
   - Shape: **Ampere → VM.Standard.A1.Flex**, **2 OCPU / 12 GB** (half the Always Free
     allowance; see "Staying always-on" below for why not all of it)
   - Networking: create a new VCN with a public subnet, and assign a public IPv4 address
   - SSH keys: paste your public key
   - If you get "Out of capacity for shape", retry later or try another availability domain.
3. **Networking → Virtual cloud networks → your VCN → Security → Security lists → Default**: add
   ingress rules for source `0.0.0.0/0`, TCP destination ports **80** and **443**.

## 2. Point a hostname at it

Any DNS name works. A free option is [DuckDNS](https://www.duckdns.org): sign in, create e.g.
`codepilot-yourname`, and set its IP to the VM's public IP. `duckdns.org` is on the Public Suffix
List, so Let's Encrypt rate limits apply per subdomain, not across all DuckDNS users.

## 3. Prepare the host

```bash
ssh ubuntu@<vm-ip>
curl -fsSL https://raw.githubusercontent.com/PrinceTomar1/codepilot/master/deploy/server-setup.sh | bash
exit   # log back in so the docker group applies
```

[`server-setup.sh`](server-setup.sh) does the following, and is safe to re-run:
- installs Docker and enables unattended security upgrades
- opens 80/443 in the host firewall (Oracle's Ubuntu image rejects them by default, separately
  from the VCN rules)
- adds swap
- creates the shared `edge` network
- installs a daily Postgres backup and a 5-minute auto-deploy timer

## 4. Start CodePilot

```bash
git clone https://github.com/PrinceTomar1/codepilot.git /opt/apps/codepilot
cd /opt/apps/codepilot/deploy
cp .env.example .env && nano .env      # domain, secrets, AI key, sign-in options
docker compose -f docker-compose.prod.yml up -d --build
```

Generate each secret with `openssl rand -base64 48 | tr -d '\n/+=' | cut -c1-48`.

For sign-in, register a GitHub OAuth App at <https://github.com/settings/developers> with:
- callback URL: `https://<CODEPILOT_DOMAIN>/api/auth/github/callback`
- homepage: `https://<CODEPILOT_DOMAIN>`

GitHub-authenticated accounts are already verified, so the app is fully usable without any mail
provider. Email/password sign-up additionally needs `MAIL_*` (e.g. a Gmail app password) or
SendGrid; see the comments in [`.env.example`](.env.example).

## 5. Start the reverse proxy

```bash
cd /opt/apps/codepilot/deploy/edge
cp .env.example .env && nano .env      # CODEPILOT_DOMAIN (and any other app hostnames)
docker compose up -d
```

Caddy fetches certificates on first request. Every hostname in the [`Caddyfile`](edge/Caddyfile)
must be set and must already resolve to the VM. Delete the blocks for apps you don't host.

Check it:
```bash
curl -s https://<CODEPILOT_DOMAIN>/actuator/health    # {"status":"UP"}
```

## Staying always-on

Oracle reclaims Always Free VMs that look idle. An A1 VM counts as idle when, over 7 days, **all**
of these are true: CPU p95 < 20%, network < 20%, and **memory < 20%**
([Oracle docs](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm)).
A demo app is mostly idle on CPU and network, so memory is what keeps it in use. On a 12 GB VM:
- the two JVM backends, Postgres and the ai-service use roughly 2.5 GB
- the Ollama fallback model, kept resident with `OLLAMA_KEEP_ALIVE=-1`, adds about 2 GB
That stays comfortably above 2.4 GB (20%). On a 24 GB VM the same workload would sit under the
threshold.

## Operating it

| Task | How |
|---|---|
| Deploy a change | Push to `master`. Within 5 minutes the `auto-deploy` timer pulls it and rebuilds only the changed app; Caddyfile changes are reloaded. Log: `journalctl -u auto-deploy` |
| Logs | `docker compose -f docker-compose.prod.yml logs -f backend` (or `ai-service`, `frontend`) |
| Backups | Daily at 02:30 to `/opt/backups/<project>-<date>.dump` (custom format), kept 14 days. Restore: `docker compose -f docker-compose.prod.yml exec -T postgres pg_restore -U codepilot -d codepilot --clean < file.dump` |
| Unlimited AI fallback | `docker compose -f docker-compose.prod.yml --profile ollama up -d`, then `docker compose -f docker-compose.prod.yml exec ollama ollama pull qwen2.5:3b-instruct`, then set `AI_FALLBACK_PROVIDER=ollama` and run `up -d` again |
| Update base images | `docker compose -f docker-compose.prod.yml pull && docker compose -f docker-compose.prod.yml up -d --build` |
