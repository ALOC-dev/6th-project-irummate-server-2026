#!/usr/bin/env bash
set -euo pipefail

# 기존 테스트 배포 진입점을 공통 배포 스크립트에 연결한다.
exec python3 "$(dirname "$0")/deploy.py" test "$@"
