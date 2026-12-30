#!/usr/bin/env bash
# Removes the images and volumes of this project, and nothing else.
set -euo pipefail
ours() { sed -n '/^realworld-kmp-/p' | sort -u; }
docker images --format '{{.Repository}}:{{.Tag}}' | ours | xargs -r docker rmi
docker volume ls --format '{{.Name}}' | ours | xargs -r docker volume rm
