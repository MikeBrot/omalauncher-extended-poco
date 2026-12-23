#!/usr/bin/env bash
set -euo pipefail

CFG_FILE="${HOME}/.config/omalauncher/backup.env"
OMA_BACKUP_REPO="${OMA_BACKUP_REPO:-MikeBrot/omalauncher-backup}"
if [ -f "$CFG_FILE" ]; then
  . "$CFG_FILE"
fi

BACKUP_WORK="${HOME}/.local/share/omalauncher-backup-repo"
NOTEBOOK_DIR="${HOME}/Notebook"
NOTES_DIR="${NOTEBOOK_DIR}/Notizen"
WIDGETS_DIR="${HOME}/.config/omalauncher/widgets"
STYLE_DIR="${HOME}/.config/omalauncher/style"
HOME_DIR="${HOME}/.config/omalauncher/home"
STAMP_FILE="${HOME}/.local/share/omalauncher-backup.last"

mkdir -p "$NOTEBOOK_DIR" "$NOTES_DIR" "$(dirname "$BACKUP_WORK")"

json_escape() {
  python3 -c 'import json,sys; print(json.dumps(sys.argv[1]))' "$1"
}

ensure_repo() {
  if ! command -v git >/dev/null 2>&1; then
    echo "Fehler: git fehlt (pacman -S git)"
    exit 1
  fi
  if command -v gh >/dev/null 2>&1; then
    gh auth setup-git >/dev/null 2>&1 || true
  fi
  if [ ! -d "$BACKUP_WORK/.git" ]; then
    rm -rf "$BACKUP_WORK"
    if ! git clone "https://github.com/${OMA_BACKUP_REPO}.git" "$BACKUP_WORK" >/dev/null 2>&1; then
      mkdir -p "$BACKUP_WORK"
      git -C "$BACKUP_WORK" init -b main >/dev/null 2>&1
      git -C "$BACKUP_WORK" remote add origin "https://github.com/${OMA_BACKUP_REPO}.git"
    fi
  else
    git -C "$BACKUP_WORK" remote set-url origin "https://github.com/${OMA_BACKUP_REPO}.git" >/dev/null 2>&1 || true
  fi
  git -C "$BACKUP_WORK" config user.name "${OMA_GIT_NAME:-Omalauncher Backup}" >/dev/null 2>&1 || true
  git -C "$BACKUP_WORK" config user.email "${OMA_GIT_EMAIL:-backup@omalauncher.local}" >/dev/null 2>&1 || true
}

cmd_status() {
  python3 - "$OMA_BACKUP_REPO" "$NOTEBOOK_DIR" "$NOTES_DIR" "$STAMP_FILE" "$BACKUP_WORK" <<'PY'
import json, os, subprocess, sys

repo, nb_dir, notes_dir, stamp_file, work_dir = sys.argv[1:6]
gh_authed = False
gh_user = ""
try:
    r = subprocess.run(["gh", "api", "user", "--jq", ".login"], capture_output=True, text=True, timeout=4)
    if r.returncode == 0 and r.stdout.strip():
        gh_authed = True
        gh_user = r.stdout.strip()
except Exception:
    pass

notes = []
if os.path.isdir(notes_dir):
    notes = [f for f in os.listdir(notes_dir) if f.endswith((".md", ".txt"))]

notebooks = []
if os.path.isdir(nb_dir):
    for f in os.listdir(nb_dir):
        if f.startswith(".") or f == "Notizen":
            continue
        notebooks.append(f)

last_backup = ""
if os.path.isfile(stamp_file):
    try:
        last_backup = open(stamp_file, encoding="utf-8").read().strip()
    except Exception:
        pass

print(json.dumps({
    "repo": repo,
    "ghAuthed": gh_authed,
    "ghUser": gh_user,
    "lastBackup": last_backup,
    "noteCount": len(notes),
    "notebookCount": len(notebooks),
    "repoReady": os.path.isdir(os.path.join(work_dir, ".git")),
}, ensure_ascii=False))
PY
}

cmd_notes_json() {
  python3 - "$NOTES_DIR" <<'PY'
import json, os, sys
from datetime import datetime

notes_dir = sys.argv[1]
out = []
if os.path.isdir(notes_dir):
    files = [f for f in os.listdir(notes_dir) if f.endswith((".md", ".txt"))]
    files.sort(key=lambda x: os.path.getmtime(os.path.join(notes_dir, x)), reverse=True)
    for f in files[:40]:
        p = os.path.join(notes_dir, f)
        try:
            txt = open(p, encoding="utf-8", errors="ignore").read().strip()
        except Exception:
            txt = ""
        lines = [ln.strip() for ln in txt.splitlines() if ln.strip()]
        title = lines[0].lstrip("#").strip() if lines else f
        preview = " ".join(lines[1:])[:140] if len(lines) > 1 else ""
        mtime = datetime.fromtimestamp(os.path.getmtime(p)).strftime("%d.%m %H:%M")
        out.append({"file": f, "title": title[:80], "preview": preview, "body": txt[:1500], "updated": mtime})
print(json.dumps(out, ensure_ascii=False))
PY
}

cmd_notebooks_json() {
  python3 - "$NOTEBOOK_DIR" <<'PY'
import json, os, sys
from datetime import datetime

nb_dir = sys.argv[1]
out = []
if os.path.isdir(nb_dir):
    entries = [e for e in os.listdir(nb_dir) if not e.startswith(".") and e != "Notizen"]
    entries.sort(key=lambda x: os.path.getmtime(os.path.join(nb_dir, x)), reverse=True)
    for name in entries[:40]:
        p = os.path.join(nb_dir, name)
        kind = "dir" if os.path.isdir(p) else "file"
        mtime = datetime.fromtimestamp(os.path.getmtime(p)).strftime("%d.%m.%Y")
        out.append({"name": name, "path": p, "kind": kind, "updated": mtime})
print(json.dumps(out, ensure_ascii=False))
PY
}

cmd_note_add() {
  local raw="${1:-}"
  if [ -z "$raw" ]; then
    echo "Leere Notiz ignoriert"
    exit 0
  fi
  local ts
  ts=$(date +"%Y%m%d-%H%M%S")
  local target="${NOTES_DIR}/notiz-${ts}.md"
  printf '%s\n' "$raw" > "$target"
  echo "Notiz gespeichert: $(basename "$target")"
}

cmd_note_del() {
  local name
  name=$(basename -- "${1:-}")
  if [ -n "$name" ] && [ -f "${NOTES_DIR}/${name}" ]; then
    rm -f "${NOTES_DIR}/${name}"
    echo "Notiz entfernt: ${name}"
  else
    echo "Notiz nicht gefunden"
  fi
}

cmd_notebook_new() {
  local title="${1:-Neues Notebook}"
  local slug
  slug=$(printf '%s' "$title" | tr '[:upper:]' '[:lower:]' | sed 's/[^a-z0-9._-]/-/g; s/--*/-/g; s/^-//; s/-$//')
  [ -n "$slug" ] || slug="notebook-$(date +%Y%m%d-%H%M%S)"
  local target="${NOTEBOOK_DIR}/${slug}.md"
  if [ ! -f "$target" ]; then
    printf '# %s\n\nErstellt am %s\n\n## Ideen & Prompts\n\n- \n' "$title" "$(date '+%Y-%m-%d %H:%M')" > "$target"
  fi
  echo "$target"
}

cmd_backup() {
  local msg="${1:-Omalauncher Backup $(date '+%Y-%m-%d %H:%M')}"
  ensure_repo
  git -C "$BACKUP_WORK" pull --rebase origin main >/dev/null 2>&1 || true

  mkdir -p "$BACKUP_WORK/Notebook" "$BACKUP_WORK/widgets" "$BACKUP_WORK/style" "$BACKUP_WORK/home"

  python3 - "$NOTEBOOK_DIR" "$BACKUP_WORK/Notebook" <<'PY'
import os, shutil, sys

src, dst = sys.argv[1], sys.argv[2]
max_bytes = 10 * 1024 * 1024
if os.path.isdir(dst):
    shutil.rmtree(dst)
os.makedirs(dst, exist_ok=True)
for root, dirs, files in os.walk(src):
    dirs[:] = [d for d in dirs if d not in (".git", "__pycache__", "node_modules", ".venv", ".cache")]
    rel = os.path.relpath(root, src)
    target_dir = dst if rel == "." else os.path.join(dst, rel)
    os.makedirs(target_dir, exist_ok=True)
    for fn in files:
        if fn.startswith("."):
            continue
        sp = os.path.join(root, fn)
        if os.path.islink(sp):
            continue
        try:
            if os.path.getsize(sp) > max_bytes:
                continue
            shutil.copy2(sp, os.path.join(target_dir, fn))
        except Exception:
            pass
PY

  rm -f "$BACKUP_WORK"/widgets/*.owl
  if [ -d "$WIDGETS_DIR" ]; then
    for f in "$WIDGETS_DIR"/*.owl; do
      [ -f "$f" ] || continue
      cp -f "$f" "$BACKUP_WORK/widgets/"
    done
  fi
  [ -f "$STYLE_DIR/style.toml" ] && cp -f "$STYLE_DIR/style.toml" "$BACKUP_WORK/style/style.toml"
  [ -f "$HOME_DIR/layout.toml" ] && cp -f "$HOME_DIR/layout.toml" "$BACKUP_WORK/home/layout.toml"

  cat > "$BACKUP_WORK/README.md" <<EOF
# Omalauncher Backup (${OMA_BACKUP_REPO})

Letztes Backup: $(date '+%Y-%m-%d %H:%M:%S %Z')

Enthält Gemini Notebooks, Notizen, eigene .owl Widgets sowie style.toml und layout.toml.
EOF

  git -C "$BACKUP_WORK" add -A
  if git -C "$BACKUP_WORK" diff --cached --quiet; then
    date '+%d.%m.%Y %H:%M' > "$STAMP_FILE"
    echo "Backup aktuell (keine neuen Änderungen)"
    exit 0
  fi
  git -C "$BACKUP_WORK" commit -m "$msg" >/dev/null
  git -C "$BACKUP_WORK" branch -M main >/dev/null 2>&1 || true
  if git -C "$BACKUP_WORK" push -u origin main >/dev/null 2>&1; then
    date '+%d.%m.%Y %H:%M' > "$STAMP_FILE"
    echo "Backup auf GitHub (${OMA_BACKUP_REPO}) erfolgreich!"
  else
    echo "Fehler beim GitHub Push (gh auth login prüfen)"
    exit 1
  fi
}

cmd_restore() {
  ensure_repo
  if ! git -C "$BACKUP_WORK" pull --ff-only origin main >/dev/null 2>&1; then
    git -C "$BACKUP_WORK" fetch origin main >/dev/null 2>&1 || true
    git -C "$BACKUP_WORK" reset --hard origin/main >/dev/null 2>&1 || true
  fi
  mkdir -p "$NOTEBOOK_DIR" "$WIDGETS_DIR" "$STYLE_DIR" "$HOME_DIR"
  if [ -d "$BACKUP_WORK/Notebook" ]; then
    cp -a "$BACKUP_WORK/Notebook/." "$NOTEBOOK_DIR/"
  fi
  if [ -d "$BACKUP_WORK/widgets" ]; then
    for f in "$BACKUP_WORK/widgets"/*.owl; do
      [ -f "$f" ] || continue
      cp -f "$f" "$WIDGETS_DIR/"
    done
  fi
  [ -f "$BACKUP_WORK/style/style.toml" ] && cp -f "$BACKUP_WORK/style/style.toml" "$STYLE_DIR/style.toml"
  [ -f "$BACKUP_WORK/home/layout.toml" ] && cp -f "$BACKUP_WORK/home/layout.toml" "$HOME_DIR/layout.toml"
  echo "Wiederherstellung von ${OMA_BACKUP_REPO} abgeschlossen!"
}

cmd_set_repo() {
  local repo="${1:-}"
  if [ -z "$repo" ]; then
    echo "Verwendung: oma-github-backup set-repo Benutzer/Repo"
    exit 1
  fi
  mkdir -p "$(dirname "$CFG_FILE")"
  printf 'OMA_BACKUP_REPO=%s\n' "$repo" > "$CFG_FILE"
  echo "Backup-Repo gesetzt: $repo"
}

case "${1:-status}" in
  status) cmd_status ;;
  notes-json) cmd_notes_json ;;
  notebooks-json) cmd_notebooks_json ;;
  note-add) shift; cmd_note_add "${1:-}" ;;
  note-del) shift; cmd_note_del "${1:-}" ;;
  notebook-new) shift; cmd_notebook_new "${1:-}" ;;
  backup) shift; cmd_backup "${1:-}" ;;
  restore) cmd_restore ;;
  set-repo) shift; cmd_set_repo "${1:-}" ;;
  *) echo "Befehle: status | notes-json | notebooks-json | note-add | note-del | notebook-new | backup | restore | set-repo" ;;
esac
