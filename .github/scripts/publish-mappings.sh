#!/usr/bin/env bash
# Publishes the bundled mappings to the published-mappings branch, where installed clients download the mapping for a
# game build they don't bundle. Each mapping goes to v<format>/<sha256>.json, keyed by its format and the lowercase
# SHA-256 of the osclient.exe it was made from, next to <sha256>.json.sig: the base64 of the Ed25519 signature over the
# exact bytes of the .json, on one line. A file that is already published unchanged keeps its signature; files are
# never deleted.
#
# Usage: publish-mappings.sh [--dry-run]. Run from the root of a checkout of the released commit whose origin it may
# push to. Reads MAPPINGS_SIGNING_KEY, the Ed25519 private key as PKCS#8 PEM, and pushes with the checkout's
# credentials (the job's GITHUB_TOKEN). The key's public half must be one of RemoteMappings.PUBLIC_KEYS, or the client
# would reject everything signed with it. Only the newest commit of origin/$BRANCH (default master) publishes, so
# re-running an older release never puts back a mapping a newer commit corrected. --dry-run prints what would be
# copied, signed and pushed, and pushes nothing; without a key it skips the signing.
set -euo pipefail

branch='published-mappings'
source_branch="${BRANCH:-master}"
mappings=api/src/main/resources/mappings
trusted_keys=client/src/main/java/com/kraken/client/mapping/RemoteMappings.java
# An Ed25519 SubjectPublicKeyInfo in base64: a fixed 12-byte header, then the 32-byte key
key_pattern='MCowBQYDK2VwAyEA[A-Za-z0-9+/]{43}='

dry_run=false
case "${1:-}" in
  --dry-run) dry_run=true ;;
  "") ;;
  *)
    echo "Usage: $0 [--dry-run]" >&2
    exit 2
    ;;
esac

fail() {
  echo "::error::$1" >&2
  exit 1
}

tip="$(git ls-remote --heads origin "refs/heads/$source_branch" | cut -f1)"
head="$(git rev-parse HEAD)"
if [[ -n "$tip" && "$tip" != "$head" ]]; then
  if [[ "$dry_run" == true ]]; then
    echo "Warning: HEAD isn't the tip of $source_branch ($tip); a real run publishes nothing from here"
  else
    echo "::notice::HEAD ($head) isn't the tip of $source_branch ($tip), whose run publishes the mappings; nothing to do"
    exit 0
  fi
fi

work="$(mktemp -d)"
store="$work/store"
cleanup() {
  if [[ -d "$store" ]]; then
    git worktree remove --force "$store" > /dev/null 2>&1 || true
  fi
  rm -rf "$work"
}
trap cleanup EXIT

key=""
if [[ -n "${MAPPINGS_SIGNING_KEY:-}" ]]; then
  key="$work/signing-key.pem"
  (
    umask 077
    printf '%s\n' "$MAPPINGS_SIGNING_KEY" > "$key"
  )
  openssl pkey -in "$key" -pubout -out "$work/public-key.pem" 2> /dev/null ||
    fail "MAPPINGS_SIGNING_KEY isn't a private key in PEM form"
  public_key="$(openssl pkey -in "$key" -pubout -outform DER | base64 -w0)"
  if [[ ! "$public_key" =~ ^$key_pattern$ ]]; then
    fail "MAPPINGS_SIGNING_KEY isn't an Ed25519 key"
  fi
  if ! grep -qxF "$public_key" < <(grep -oE "$key_pattern" "$trusted_keys" || true); then
    message="the public half of MAPPINGS_SIGNING_KEY, $public_key, isn't in RemoteMappings.PUBLIC_KEYS, so clients would reject what it signs"
    if [[ "$dry_run" == true ]]; then
      echo "Warning: $message; a real run stops here"
    else
      fail "$message"
    fi
  fi
elif [[ "$dry_run" == true ]]; then
  echo "No MAPPINGS_SIGNING_KEY: a real run stops here; listing what it would publish without signing"
else
  fail "MAPPINGS_SIGNING_KEY is not set, so the mappings can't be signed; add the secret and re-run the job to publish them"
fi

# The store's current state, or a new orphan branch with only the README when it doesn't exist yet. ls-remote exits 2
# for a branch that doesn't exist, and with another code when it can't ask
exists=0
git ls-remote --exit-code --heads origin "$branch" > /dev/null || exists=$?
if ((exists != 0 && exists != 2)); then
  fail "could not ask origin for the $branch branch (git ls-remote exited $exists)"
fi
# The signatures are over the exact bytes, so git must never convert the store's line endings, whatever the machine's
# core.autocrlf says
store_git() {
  git -c core.autocrlf=false -C "$store" "$@"
}
if ((exists == 0)); then
  git fetch --quiet --no-tags origin "+refs/heads/$branch:refs/remotes/origin/$branch"
  git -c core.autocrlf=false worktree add --quiet --detach "$store" "origin/$branch"
else
  echo "The $branch branch doesn't exist yet; starting it"
  git -c core.autocrlf=false worktree add --quiet --detach "$store"
  store_git checkout --quiet --orphan "$branch"
  store_git rm -rfq .
  cat > "$store/README.md" << 'EOF'
# Published mappings

The mappings installed Kraken clients download for game builds they don't bundle. Only the Build workflow writes to
this branch (`.github/scripts/publish-mappings.sh` on `master`), each time a commit to `master` is released.

`v<format>/<sha256>.json` is the mapping made from the `osclient.exe` with that lowercase SHA-256, in mapping format
`<format>`. `<sha256>.json.sig` is the base64 of the Ed25519 signature over the exact bytes of the `.json`, on one
line. The client uses a mapping only if the signature verifies with a key it trusts, the mapping's `sha256` and
`version` match the running game, and its `format` is the one it reads. Files are never deleted; a file changes only
when the same build's mapping is corrected.

See `docs/developer/mapping-format.md` on `master`.
EOF
fi

sign() {
  openssl pkeyutl -sign -rawin -inkey "$key" -in "$1" | base64 -w0 > "$1.sig"
}

verifies() {
  local signature="$work/signature.bin"
  [[ -f "$1.sig" ]] || return 1
  base64 -d "$1.sig" > "$signature" 2> /dev/null || return 1
  openssl pkeyutl -verify -pubin -inkey "$work/public-key.pem" -rawin -in "$1" -sigfile "$signature" > /dev/null 2>&1
}

published=()
shopt -s nullglob
for json in "$mappings"/*.json; do
  format="$(jq -r '.format // empty' "$json")"
  sha256="$(jq -r '.sha256 // empty' "$json")"
  version="$(jq -r '.version // empty' "$json")"
  if [[ -z "$format" ]]; then
    echo "::warning file=$json::$json has no format field, so it isn't published"
    continue
  fi
  if [[ ! "$format" =~ ^[1-9][0-9]*$ ]]; then
    fail "$json has format '$format', not a positive whole number"
  fi
  sha256="${sha256,,}"
  if [[ ! "$sha256" =~ ^[0-9a-f]{64}$ ]]; then
    fail "$json has sha256 '$sha256', not a SHA-256"
  fi
  target="v$format/$sha256.json"
  destination="$store/$target"

  copy=true
  if [[ -f "$destination" ]] && cmp -s "$json" "$destination"; then
    copy=false
  fi
  # An unchanged file is signed again only when its signature doesn't verify with the current key, as after a rotation
  resign=false
  if [[ "$copy" == false && -n "$key" ]] && ! verifies "$destination"; then
    resign=true
  fi
  if [[ "$copy" == false && "$resign" == false ]]; then
    echo "$version: $target is published already"
    continue
  fi

  if [[ "$copy" == true ]]; then
    echo "$version: copy $json to $target"
    mkdir -p "$(dirname "$destination")"
    cp "$json" "$destination"
  fi
  if [[ -z "$key" ]]; then
    echo "$version: would sign $target.sig"
  else
    echo "$version: sign $target.sig"
    sign "$destination"
    verifies "$destination" || fail "the new signature of $target doesn't verify with the key's public half"
  fi
  published+=("$version (${sha256:0:12})")
done

if ((${#published[@]} == 0)); then
  echo "Nothing to publish"
  exit 0
fi

store_git add --all
if store_git diff --cached --quiet; then
  echo "Nothing to publish"
  exit 0
fi
summary="$(printf '%s, ' "${published[@]}")"
message="chore(mappings): publish ${summary%, }"
if [[ "$dry_run" == true ]]; then
  echo "Would commit to $branch as github-actions[bot] and push: $message"
  store_git status --short
  exit 0
fi
store_git -c user.name='github-actions[bot]' \
  -c user.email='41898282+github-actions[bot]@users.noreply.github.com' commit --quiet -m "$message"
# From the main checkout, whose credentials are the job's; the worktree shares its objects
git push --quiet origin "$(store_git rev-parse HEAD):refs/heads/$branch"
echo "Pushed to $branch: $message"
