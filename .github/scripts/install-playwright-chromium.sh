#!/usr/bin/env bash
# Installs Playwright's Chromium for the e2e project in the current directory, leaving what
# `playwright install --with-deps chromium` leaves, without depending on a package mirror when nothing is missing.
#
# The browser download is skipped when the workflow restored ~/.cache/ms-playwright for this Playwright version.
# Playwright's own dry run simulates the install of Chromium's system packages with `apt-get install -s` and exits
# non-zero when one is missing. When cached .deb archives exist in ~/.cache/playwright-apt (restored beside the
# browsers), installing them offline via `dpkg -i` satisfies `apt-get install -s` even on runner images whose APT
# lists omit Ubuntu's `universe` component (such as AWS ubuntu-26.04 20261207.23.1). On a cold cache where APT still
# cannot locate Ubuntu archive packages after `apt-get update`, a temporary GPG-verified Ubuntu `main universe`
# source is configured from the runner's preinstalled `/usr/share/keyrings/ubuntu-archive-keyring.gpg` so the missing
# .deb files can be installed and cached for later runs.
set -euo pipefail

playwright="${PLAYWRIGHT_BIN:-./node_modules/.bin/playwright}"
archives="${PLAYWRIGHT_APT_ARCHIVES:-$HOME/.cache/playwright-apt}"
sudo_cmd="${PLAYWRIGHT_SUDO-sudo}"
os_release="${PLAYWRIGHT_OS_RELEASE:-/etc/os-release}"
sources_dir="${PLAYWRIGHT_APT_SOURCES_DIR:-/etc/apt/sources.list.d}"
keyring="${PLAYWRIGHT_UBUNTU_KEYRING:-/usr/share/keyrings/ubuntu-archive-keyring.gpg}"

if [[ ! -x "$playwright" ]]; then
  echo "::error::$playwright is missing: run npm ci in the e2e project first."
  exit 1
fi

run_priv() {
  if [[ -n "$sudo_cmd" ]]; then
    "$sudo_cmd" "$@"
  else
    "$@"
  fi
}

fallback_source="$sources_dir/playwright-ubuntu-archive.sources"
created_fallback_source=false
cleanup() {
  if [[ "$created_fallback_source" == true ]]; then
    run_priv rm -f "$fallback_source" || true
  fi
}
trap cleanup EXIT

"$playwright" install chromium

report=""
status=0
dry_run() {
  status=0
  report="$("$playwright" install-deps --dry-run chromium 2>&1)" || status=$?
}

dry_run
if [[ "$status" -eq 0 ]]; then
  echo "$report"
  echo "Chromium's system dependencies are already installed; apt-get not needed."
  exit 0
fi

shopt -s nullglob
cached_debs=("$archives"/*.deb)
shopt -u nullglob
if [[ "${#cached_debs[@]}" -gt 0 ]]; then
  echo "Installing ${#cached_debs[@]} cached .deb package(s) from $archives offline."
  if ! run_priv dpkg -i "${cached_debs[@]}"; then
    run_priv apt-get install -f -y --no-install-recommends || true
  fi
  dry_run
  if [[ "$status" -eq 0 ]]; then
    echo "Chromium's system dependencies are installed from cached .deb packages."
    exit 0
  fi
fi

echo "$report"

apt_lacks_packages() {
  grep -Eq 'Unable to locate package|has no installation candidate' <<< "$report"
}

parse_missing() {
  missing=()
  local pkg
  while IFS= read -r pkg; do
    [[ -n "$pkg" ]] && missing+=("$pkg")
  done < <(sed -n 's/^  \([a-z0-9][a-z0-9.+-]*\)$/\1/p' <<< "$report")
}

missing=()
parse_missing

ensure_ubuntu_archive_source() {
  [[ -r "$os_release" && -r "$keyring" ]] || return 1
  local os_id codename arch archive_uri
  os_id="$(awk -F= '$1 == "ID" { gsub(/["'\''[:space:]]/, "", $2); print $2; exit }' "$os_release")"
  codename="$(awk -F= '$1 == "VERSION_CODENAME" { gsub(/["'\''[:space:]]/, "", $2); print $2; exit }' "$os_release")"
  [[ "$os_id" == "ubuntu" && -n "$codename" ]] || return 1
  arch="$(dpkg --print-architecture)"
  if [[ "$arch" == "amd64" || "$arch" == "i386" ]]; then
    archive_uri="http://archive.ubuntu.com/ubuntu/"
  else
    archive_uri="http://ports.ubuntu.com/ubuntu-ports/"
  fi
  echo "Configuring GPG-verified Ubuntu archive ($codename main universe) for missing Playwright dependencies."
  run_priv mkdir -p "$sources_dir"
  run_priv tee "$fallback_source" > /dev/null <<EOF
Types: deb
URIs: $archive_uri
Suites: $codename $codename-updates $codename-security
Components: main universe
Signed-By: $keyring
EOF
  created_fallback_source=true
}

if apt_lacks_packages || [[ "${#missing[@]}" -eq 0 ]]; then
  echo "Refreshing APT package lists before resolving missing Chromium dependencies."
  run_priv apt-get update || true
  dry_run
  if [[ "$status" -eq 0 ]]; then
    echo "Chromium's system dependencies are installed."
    exit 0
  fi
  parse_missing
  if apt_lacks_packages || [[ "${#missing[@]}" -eq 0 ]]; then
    if ensure_ubuntu_archive_source; then
      run_priv apt-get update
      dry_run
      echo "$report"
      parse_missing
    fi
  fi
fi

if [[ "${#missing[@]}" -gt 0 ]]; then
  echo "Installing ${#missing[@]} missing package(s) and caching .deb files in $archives."
  mkdir -p "$archives/partial"
  installed=0
  run_priv apt-get install -y --no-install-recommends \
    -o Dir::Cache::Archives="$archives" -o APT::Keep-Downloaded-Packages=true "${missing[@]}" || installed=$?
  # apt leaves partial/ to its sandbox user, mode 0700, which the cache could not read back.
  run_priv rm -rf "$archives/partial"
  run_priv chmod -R a+rX "$archives"
  if [[ "$installed" -eq 0 ]] && "$playwright" install-deps --dry-run chromium; then
    echo "Chromium's system dependencies are installed."
    exit 0
  fi
fi

echo "Installing Chromium's system dependencies with apt-get update and install."
"$playwright" install-deps chromium
