#!/usr/bin/env bash
# Removes the images and volumes of this project, and nothing else.
set -euo pipefail
docker images --format '{{.Repository}}' | grep '^realworld-kmp-' | sort -u | xargs -r docker rmi
docker volume ls --format '{{.Name}}' | grep '^realworld-kmp-' | xargs -r docker volume rm
