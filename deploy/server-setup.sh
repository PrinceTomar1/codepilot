#!/usr/bin/env bash
# One-time (idempotent) setup of a fresh Ubuntu 22.04/24.04 host -- written for an Oracle Cloud
# "Always Free" Ampere A1 VM, works on any Ubuntu server. Run as the default sudo-capable user:
#
#   curl -fsSL https://raw.githubusercontent.com/PrinceTomar1/codepilot/master/deploy/server-setup.sh | bash
#
# What it does:
#   1. Installs Docker Engine + the compose plugin and enables unattended security upgrades.
#   2. Opens ports 80/443 in the host firewall (Oracle's Ubuntu images REJECT everything but SSH
#      in iptables, independently of the VCN security list -- both must allow the traffic).
#   3. Adds a swap file so image builds can't OOM-kill running services.
#   4. Creates the shared "edge" Docker network and /opt/apps, /opt/backups.
#   5. Installs a daily Postgres backup job and an auto-deploy timer (see deploy/README.md).
set -euo pipefail

if [[ $EUID -eq 0 ]]; then SUDO=""; else SUDO="sudo"; fi
TARGET_USER="${SUDO_USER:-$USER}"

echo "==> Packages"
$SUDO apt-get update -y
$SUDO DEBIAN_FRONTEND=noninteractive apt-get install -y ca-certificates curl git gnupg \
  unattended-upgrades iptables-persistent netfilter-persistent
$SUDO dpkg-reconfigure -f noninteractive unattended-upgrades

echo "==> Host firewall: allow HTTP/HTTPS"
# Live rules: insert before Oracle's catch-all REJECT (or append if there is none).
for spec in "tcp 80" "tcp 443" "udp 443"; do
  read -r proto port <<<"$spec"
  if ! $SUDO iptables -C INPUT -p "$proto" -m state --state NEW -m "$proto" --dport "$port" -j ACCEPT 2>/dev/null; then
    pos=$($SUDO iptables -L INPUT --line-numbers -n | awk '$2=="REJECT"{print $1; exit}')
    if [[ -n "$pos" ]]; then
      $SUDO iptables -I INPUT "$pos" -p "$proto" -m state --state NEW -m "$proto" --dport "$port" -j ACCEPT
    else
      $SUDO iptables -A INPUT -p "$proto" -m state --state NEW -m "$proto" --dport "$port" -j ACCEPT
    fi
  fi
done
# Persisted rules: edit Oracle's rules file in place instead of `netfilter-persistent save`,
# which would also persist Docker's own (container-IP-specific) chains across reboots.
RULES=/etc/iptables/rules.v4
if [[ -f "$RULES" ]] && grep -q -- '-A INPUT -j REJECT' "$RULES"; then
  for spec in "tcp 80" "tcp 443" "udp 443"; do
    read -r proto port <<<"$spec"
    line="-A INPUT -p $proto -m state --state NEW -m $proto --dport $port -j ACCEPT"
    grep -qF -- "$line" "$RULES" || $SUDO sed -i "0,/-A INPUT -j REJECT/s//${line//\//\\/}\n&/" "$RULES"
  done
fi

echo "==> Docker"
if ! command -v docker >/dev/null 2>&1; then
  $SUDO install -m 0755 -d /etc/apt/keyrings
  curl -fsSL https://download.docker.com/linux/ubuntu/gpg | $SUDO gpg --dearmor --yes -o /etc/apt/keyrings/docker.gpg
  $SUDO chmod a+r /etc/apt/keyrings/docker.gpg
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.gpg] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" \
    | $SUDO tee /etc/apt/sources.list.d/docker.list >/dev/null
  $SUDO apt-get update -y
  $SUDO apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
fi
$SUDO usermod -aG docker "$TARGET_USER"
# Cap container log size so a chatty service can't fill the boot volume.
if [[ ! -f /etc/docker/daemon.json ]]; then
  echo '{"log-driver":"json-file","log-opts":{"max-size":"20m","max-file":"3"}}' | $SUDO tee /etc/docker/daemon.json >/dev/null
  $SUDO systemctl restart docker
fi
$SUDO systemctl enable --now docker

echo "==> Swap"
if ! swapon --show | grep -q '/swapfile'; then
  $SUDO fallocate -l 4G /swapfile
  $SUDO chmod 600 /swapfile
  $SUDO mkswap /swapfile
  $SUDO swapon /swapfile
  grep -q '^/swapfile' /etc/fstab || echo '/swapfile none swap sw 0 0' | $SUDO tee -a /etc/fstab >/dev/null
fi

echo "==> Directories and Docker network"
$SUDO mkdir -p /opt/apps /opt/backups
$SUDO chown "$TARGET_USER":"$TARGET_USER" /opt/apps /opt/backups
$SUDO docker network inspect edge >/dev/null 2>&1 || $SUDO docker network create edge

echo "==> Daily Postgres backups (02:30 server time, 14 days kept)"
$SUDO tee /usr/local/bin/backup-postgres >/dev/null <<'SCRIPT'
#!/usr/bin/env bash
# Dumps every running container whose compose service is named "postgres".
set -euo pipefail
stamp=$(date +%F)
for c in $(docker ps --filter label=com.docker.compose.service=postgres --format '{{.Names}}'); do
  project=$(docker inspect -f '{{ index .Config.Labels "com.docker.compose.project" }}' "$c")
  user=$(docker exec "$c" printenv POSTGRES_USER)
  db=$(docker exec "$c" printenv POSTGRES_DB)
  docker exec "$c" pg_dump -U "$user" -d "$db" --format=custom > "/opt/backups/${project}-${stamp}.dump"
done
find /opt/backups -name '*.dump' -mtime +14 -delete
SCRIPT
$SUDO chmod +x /usr/local/bin/backup-postgres
echo "30 2 * * * root /usr/local/bin/backup-postgres >> /var/log/backup-postgres.log 2>&1" \
  | $SUDO tee /etc/cron.d/backup-postgres >/dev/null

echo "==> Auto-deploy: rebuild an app when its default branch gets new commits"
$SUDO tee /usr/local/bin/auto-deploy >/dev/null <<'SCRIPT'
#!/usr/bin/env bash
# For each git checkout under /opt/apps that has deploy/docker-compose.prod.yml: fetch, and if
# the remote default branch moved, fast-forward and rebuild just that app.
set -uo pipefail
for repo in /opt/apps/*/; do
  compose="$repo/deploy/docker-compose.prod.yml"
  [[ -f "$compose" && -d "$repo/.git" ]] || continue
  cd "$repo" || continue
  branch=$(git rev-parse --abbrev-ref HEAD)
  git fetch --quiet origin "$branch" || continue
  if [[ "$(git rev-parse HEAD)" != "$(git rev-parse "origin/$branch")" ]]; then
    echo "$(date -Is) deploying $(basename "$repo") $(git rev-parse --short "origin/$branch")"
    git merge --ff-only --quiet "origin/$branch" \
      && (cd deploy && docker compose -f docker-compose.prod.yml up -d --build --remove-orphans) \
      && docker image prune -f >/dev/null
    # Repos that also carry the shared reverse proxy: apply Caddyfile changes without downtime.
    if [[ -f deploy/edge/docker-compose.yml && -f deploy/edge/.env ]]; then
      (cd deploy/edge && docker compose up -d && docker compose exec -T caddy caddy reload --config /etc/caddy/Caddyfile --adapter caddyfile)
    fi
  fi
done
SCRIPT
$SUDO chmod +x /usr/local/bin/auto-deploy
$SUDO tee /etc/systemd/system/auto-deploy.service >/dev/null <<UNIT
[Unit]
Description=Pull and rebuild apps under /opt/apps when their branch changes
After=docker.service network-online.target
[Service]
Type=oneshot
User=$TARGET_USER
ExecStart=/usr/local/bin/auto-deploy
UNIT
$SUDO tee /etc/systemd/system/auto-deploy.timer >/dev/null <<'UNIT'
[Unit]
Description=Check for new commits every 5 minutes
[Timer]
OnBootSec=2min
OnUnitActiveSec=5min
[Install]
WantedBy=timers.target
UNIT
$SUDO systemctl daemon-reload
$SUDO systemctl enable --now auto-deploy.timer

echo
echo "Done. Log out and back in (docker group), then follow deploy/README.md."
