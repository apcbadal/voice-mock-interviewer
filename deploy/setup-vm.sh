#!/usr/bin/env bash
# One-time setup on the Oracle VM so GitHub Actions can deploy. Run it on the VM:
#
#   bash <(curl -fsSL https://raw.githubusercontent.com/apcbadal/voice-mock-interviewer/main/deploy/setup-vm.sh)
#
# It
#   - finds the folder the bot runs from (or takes it as the first argument),
#   - turns that folder into a git checkout of main, keeping .env and the database volume,
#   - creates a deploy SSH key that can ONLY run the deploy script (forced command), and
#   - prints the values to add in GitHub, Settings > Secrets and variables > Actions.
#
# Safe to run again; it reuses what is already set up.
set -euo pipefail
USER="${USER:-$(id -un)}"

REPO_URL="${REPO_URL:-https://github.com/apcbadal/voice-mock-interviewer.git}"
KEY="$HOME/.ssh/interviewloop_deploy"
WRAPPER="$HOME/bin/interviewloop-deploy"

say() { printf '\n\033[1m%s\033[0m\n' "$*"; }
die() { printf '\nError: %s\n' "$*" >&2; exit 1; }

# --- prerequisites -------------------------------------------------------------------
docker ps >/dev/null 2>&1 || die "$USER can't run docker without sudo. Run: sudo usermod -aG docker $USER
then log out, log back in, and run this script again."
command -v git >/dev/null || { say "Installing git"; sudo apt-get update -qq && sudo apt-get install -y -qq git; }

# --- project folder ----------------------------------------------------------------
DEPLOY_DIR="${1:-}"
if [ -z "$DEPLOY_DIR" ]; then
  DEPLOY_DIR="$(docker ps --filter label=com.docker.compose.service=app \
      --format '{{.Label "com.docker.compose.project.working_dir"}}' | head -1)"
fi
[ -n "$DEPLOY_DIR" ] || die "Couldn't find the running bot. Pass its folder: bash setup-vm.sh /path/to/voice-mock-interviewer"
DEPLOY_DIR="$(cd "$DEPLOY_DIR" && pwd)"
[ -f "$DEPLOY_DIR/docker-compose.yml" ] || die "$DEPLOY_DIR has no docker-compose.yml"
[ -f "$DEPLOY_DIR/.env" ] || die "$DEPLOY_DIR has no .env; the deploy needs the bot's keys there"
say "Project folder: $DEPLOY_DIR"

cd "$DEPLOY_DIR"
if [ ! -d .git ]; then
  say "Turning the folder into a git checkout (your .env stays as it is)"
  BACKUP_TAR="$HOME/interviewloop-files-before-git-$(date -u +%Y%m%d-%H%M%S).tar.gz"
  tar --exclude=.env -czf "$BACKUP_TAR" -C "$DEPLOY_DIR" . && echo "Copy of the current files: $BACKUP_TAR"
  git init -q -b main
  git remote add origin "$REPO_URL"
fi
git fetch -q origin main
# Keep whatever is running now; the first GitHub deploy checks out and rebuilds main.
git reset -q origin/main
git branch -q --set-upstream-to=origin/main main 2>/dev/null || true
echo "Checked out: $(git log -1 --format='%h %s' origin/main)"

# --- deploy entry point (the only thing the deploy key may run) --------------------------
mkdir -p "$HOME/bin"
cat > "$WRAPPER" <<EOF
#!/usr/bin/env bash
# Forced command for the GitHub Actions deploy key (see ~/.ssh/authorized_keys).
# Accepts only "deploy <commit sha on main>" and runs deploy/deploy.sh from that commit.
set -euo pipefail
cmd="\${SSH_ORIGINAL_COMMAND:-}"
if [[ ! "\$cmd" =~ ^deploy\ ([0-9a-f]{40})\$ ]]; then
  echo "Only 'deploy <40-character commit sha>' is allowed." >&2
  exit 2
fi
sha="\${BASH_REMATCH[1]}"
exec 9>/tmp/interviewloop-deploy.lock
flock -w 900 9 || { echo "Another deploy is still running." >&2; exit 3; }
cd "$DEPLOY_DIR"
git fetch -q origin main
git merge-base --is-ancestor "\$sha" origin/main 2>/dev/null || { echo "\$sha is not on main." >&2; exit 2; }
exec bash <(git show "\$sha:deploy/deploy.sh") "\$sha"
EOF
chmod 700 "$WRAPPER"

# --- deploy key ------------------------------------------------------------------------
install -m 700 -d "$HOME/.ssh"
touch "$HOME/.ssh/authorized_keys" && chmod 600 "$HOME/.ssh/authorized_keys"
if ! grep -q "github-actions-interviewloop" "$HOME/.ssh/authorized_keys"; then
  [ -f "$KEY" ] || ssh-keygen -q -t ed25519 -N "" -C "github-actions-interviewloop" -f "$KEY"
  echo "restrict,command=\"$WRAPPER\" $(cat "$KEY.pub")" >> "$HOME/.ssh/authorized_keys"
  NEW_KEY=1
else
  NEW_KEY=0
fi

# --- values for GitHub --------------------------------------------------------------------
IP="$(curl -fsS --max-time 5 https://ifconfig.me 2>/dev/null || hostname -I | awk '{print $1}')"
say "Add these in GitHub: Settings > Secrets and variables > Actions"
echo
echo "Variables tab:"
echo "  VM_HOST = $IP"
echo "  VM_USER = $USER"
echo
echo "Secrets tab, VM_KNOWN_HOSTS (all lines):"
for f in /etc/ssh/ssh_host_*_key.pub; do echo "$IP $(cut -d' ' -f1,2 "$f")"; done
echo
if [ "$NEW_KEY" = 1 ] || [ -f "$KEY" ]; then
  echo "Secrets tab, VM_SSH_KEY (everything from BEGIN to END, inclusive):"
  cat "$KEY"
  echo
  say "After saving VM_SSH_KEY in GitHub, delete the private key from this VM:"
  echo "  rm $KEY"
  echo "(The VM only needs the public half, which is in ~/.ssh/authorized_keys.)"
else
  echo "The deploy key is already installed and its private half was removed from this VM."
  echo "To make a new one: remove the github-actions-interviewloop line from ~/.ssh/authorized_keys and run this again."
fi
say "Done. Every push to main that passes the tests will now deploy here."
