#!/usr/bin/env bash
set -euo pipefail

repository='ghcr.io/aloc-dev/irummate-server'
current_tag="$repository:test-current"
backup_tag="$repository:test-backup"
compose=(docker compose --env-file .env.test -f docker-compose.test.yml)

app_responds() {
  curl --fail --silent --max-time 3 'http://127.0.0.1:8080/api/notices?size=1' >/dev/null
}

previous_image=$(docker image inspect --format '{{.Id}}' "$current_tag" 2>/dev/null || true)

# Seed the last healthy image when this deploy script runs for the first time.
if [[ -z "$previous_image" ]] && app_responds; then
  previous_image=$(docker container inspect --format '{{if .State.Running}}{{.Image}}{{end}}' irummate-test-app 2>/dev/null || true)
  if [[ -n "$previous_image" ]]; then
    docker image tag "$previous_image" "$current_tag"
  fi
fi

"${compose[@]}" pull app
expected_image=$(docker image inspect --format '{{.Id}}' "$repository:test")
"${compose[@]}" up -d

ready=false
deadline=$((SECONDS + 60))
while ((SECONDS < deadline)); do
  if app_responds; then
    ready=true
    break
  fi
  sleep 2
done

if [[ "$ready" != true ]]; then
  echo 'Test backend did not become ready. Keeping the last healthy image and backup.' >&2
  exit 1
fi

deployed_image=$(docker container inspect --format '{{if .State.Running}}{{.Image}}{{end}}' irummate-test-app)
if [[ "$deployed_image" != "$expected_image" ]]; then
  echo 'The running test backend does not match the pulled image.' >&2
  exit 1
fi
if [[ -n "$previous_image" && "$previous_image" != "$deployed_image" ]]; then
  docker image tag "$previous_image" "$backup_tag"
fi
docker image tag "$deployed_image" "$current_tag"

if ! docker image inspect "$backup_tag" >/dev/null 2>&1; then
  echo 'Skipping image cleanup until the first backup is available.'
  exit 0
fi

# Use the build label for new images and the registry digest for older ones.
dangling_images=$(docker image ls --quiet --no-trunc --filter dangling=true)
while IFS= read -r image; do
  [[ -n "$image" ]] || continue
  metadata=$(docker image inspect --format '{{with .Config.Labels}}{{index . "com.irummate.environment"}}{{end}}{{range .RepoDigests}}{{println}}{{println .}}{{end}}' "$image") || continue
  if grep -Fxq 'test' <<< "$metadata" || grep -Fq "$repository@" <<< "$metadata"; then
    docker image rm --no-prune "$image" || echo "Could not remove unused test image: $image" >&2
  fi
done <<< "$dangling_images"
