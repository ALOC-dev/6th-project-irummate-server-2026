#!/usr/bin/env python3
"""Deploy an exact release and restore the last healthy app image on failure."""

import argparse
import os
import re
import subprocess
import sys
import time
from pathlib import Path
from datetime import datetime, timezone

sys.path.insert(0, str(Path(__file__).resolve().parent))
import log_maintenance as logs

REPOSITORY = "ghcr.io/aloc-dev/irummate-server"
SHA = re.compile(r"[0-9a-f]{40}")
ENVIRONMENTS = {
    "test": ("test", "irummate-test-app", "test-api.irummate.com"),
    "prod": ("latest", "irummate-app", "api.irummate.com"),
}


def log(message):
    print(message, flush=True)


def run(*command, env=None, allow_failure=False, timeout=180):
    result = subprocess.run(command, env=env, text=True, capture_output=True, timeout=timeout)
    if result.returncode:
        if allow_failure:
            return None
        # Compose/CLI errors can contain environment values. Keep CI logs limited to the command.
        raise RuntimeError(f"{' '.join(command[:3])} failed (exit {result.returncode})")
    return result.stdout.strip()


class Deployment:
    def __init__(self, environment, sha):
        if environment not in ENVIRONMENTS or not SHA.fullmatch(sha):
            raise ValueError("Expected test/prod and a full Git commit SHA")
        self.environment = environment
        self.sha = sha
        self.started = time.monotonic_ns()
        channel, self.container, self.domain = ENVIRONMENTS[environment]
        self.channel = f"{REPOSITORY}:{channel}"
        self.current = f"{REPOSITORY}:{environment}-current"
        self.backup = f"{REPOSITORY}:{environment}-backup"
        self.candidate = f"{REPOSITORY}:{environment}-{sha}"
        self.compose = (
            "docker", "compose", "--env-file", f".env.{environment}",
            "-f", f"docker-compose.{environment}.yml",
        )

    def compose_run(self, image, *args, timeout=180, allow_failure=False):
        return run(*self.compose, *args, env=dict(os.environ, APP_IMAGE=image),
                   timeout=timeout, allow_failure=allow_failure)

    def image_id(self, image):
        return run("docker", "image", "inspect", "--format", "{{.Id}}", image, allow_failure=True)

    def running_id(self):
        return run("docker", "container", "inspect", "--format",
                   "{{if .State.Running}}{{.Image}}{{end}}", self.container, allow_failure=True)

    def tag(self, source, target):
        run("docker", "image", "tag", source, target)

    def http_status(self, url, *options):
        return run("curl", "-sS", "--max-time", "8", "-o", "/dev/null",
                   "-w", "%{http_code}", *options, url, allow_failure=True, timeout=12)

    def ready(self, expected, legacy=False):
        if self.running_id() != expected:
            return False
        status = self.http_status("http://127.0.0.1:8080/actuator/health/readiness")
        if status == "200":
            health = run("docker", "container", "inspect", "--format",
                         "{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}",
                         self.container, allow_failure=True)
            return health == "healthy" or (legacy and health == "none")
        # 첫 적용에서 Actuator가 없던 정상 이미지만 기존 공지 API로 복구 확인한다.
        if legacy and status in {"401", "403", "404"}:
            # 새 이미지의 보안 설정 오류는 정상으로 간주하지 않는다.
            probe = run("docker", "image", "inspect", "--format",
                        "{{if .Config.Healthcheck}}yes{{else}}none{{end}}", expected, allow_failure=True)
            if probe != "none":
                return False
            return self.http_status("http://127.0.0.1:8080/api/notices?size=1") == "200"
        return False

    def wait_ready(self, expected, legacy=False):
        deadline = time.monotonic() + 180
        consecutive = 0
        while time.monotonic() < deadline:
            consecutive = consecutive + 1 if self.ready(expected, legacy) else 0
            if consecutive >= 2:
                return
            time.sleep(2)
        raise RuntimeError("App did not become ready within 180 seconds")

    def save_failure_log(self, stage):
        # docker logs는 비밀값이 포함될 수 있다. 상태만 보존하고 앱 이벤트는 호스트 파일로 조회한다.
        state = logs.container_state(self.container)
        log(f"Container state: {state}")
        try:
            directory = Path.home() / ".local" / "state" / "irummate" / self.environment
            directory.mkdir(parents=True, exist_ok=True, mode=0o700)
            directory.chmod(0o700)
            stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
            path = directory / f"failed-{stage}-{stamp}.log"
            fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "w") as stream:
                stream.write(f"{stage} {self.sha} {stamp} {state}\n")
            logs.prune_failures(self.environment, time.time())
        except OSError as error:
            log(f"Could not save failed container state: {type(error).__name__}")

    def event(self, event, **details):
        logs.record(self.environment, event, build=self.sha,
                    durationMs=(time.monotonic_ns() - self.started) // 1_000_000, **details)

    def check_logging(self):
        logs.check_space(self.environment)
        directory = logs.ROOT / self.environment / "events"
        # 운영 중인 앱을 내리기 전에 새 이미지의 비루트 계정과 실제 마운트로 검사한다.
        run("docker", "run", "--rm", "--network", "none", "--entrypoint", "sh",
            "--mount", f"type=bind,src={directory},dst=/events", self.candidate, "-ec",
            'test "$(id -u)" != 0; test ! -e /events/events.jsonl || test -w /events/events.jsonl; '
            'probe=$(mktemp /events/.probe.XXXXXX); echo ok > "$probe"; rm "$probe"', timeout=30)

    def start_app(self, image):
        self.compose_run(image, "up", "-d", "--no-deps", "--pull", "never", "--force-recreate", "app", timeout=90)

    def refresh_proxy(self, image):
        # 앱만 교체하고 기존 DB는 유지한다. Nginx는 새 컨테이너 IP를 다시 조회해야 한다.
        self.compose_run(image, "up", "-d", "--no-deps", "nginx", "certbot", timeout=120)
        deadline = time.monotonic() + 30
        reloaded = False
        while time.monotonic() < deadline:
            if not reloaded:
                valid = self.compose_run(image, "exec", "-T", "nginx", "nginx", "-t",
                                         timeout=10, allow_failure=True)
                if valid is not None:
                    reloaded = self.compose_run(image, "exec", "-T", "nginx", "nginx", "-s", "reload",
                                                timeout=10, allow_failure=True) is not None
            if reloaded and self.http_status(f"https://{self.domain}/api/notices?size=1",
                                "--resolve", f"{self.domain}:443:127.0.0.1") == "200":
                return
            time.sleep(2)
        raise RuntimeError("HTTPS proxy did not return HTTP 200")

    def last_healthy(self):
        previous = self.image_id(self.current)
        if previous:
            return previous
        running = self.running_id()
        if running and self.ready(running, legacy=True):
            # 이미 정상 동작 중인 기존 서버의 첫 배포도 복구할 수 있도록 보관한다.
            self.tag(running, self.current)
            return running
        return previous

    def restore(self, previous):
        if not previous:
            self.event("rollback_unavailable")
            log("ROLLBACK UNAVAILABLE: no previous healthy image (first deployment)")
            return
        self.event("rollback_start", image=previous)
        log(f"ROLLBACK START: {previous}")
        try:
            self.tag(previous, self.current)
            self.start_app(self.current)
            self.wait_ready(previous, legacy=True)
            self.refresh_proxy(self.current)
            self.tag(previous, self.channel)
        except (RuntimeError, OSError, subprocess.TimeoutExpired) as error:
            self.event("rollback_failed", image=previous)
            log(f"ROLLBACK FAILED: {error}")
            self.save_failure_log("rollback")
        else:
            self.event("rollback_success", image=previous)
            log("ROLLBACK SUCCESS: previous healthy version is serving requests")

    def cleanup(self):
        # 다른 환경의 태그, 다른 저장소, 사용 중인 컨테이너/볼륨은 삭제하지 않는다.
        kept = {self.image_id(self.current), self.image_id(self.backup)}
        rows = run("docker", "image", "ls", "--no-trunc", "--format",
                   "{{.Repository}} {{.Tag}} {{.ID}}", allow_failure=True)
        if rows is None:
            log("Image listing failed; skipping cleanup")
            return
        for row in rows.splitlines():
            repository, tag, image = row.split()
            if (repository == REPOSITORY and image not in kept
                    and re.fullmatch(f"{self.environment}-[0-9a-f]{{40}}", tag)):
                # Keep every reference to the two healthy images, including their commit tags.
                if run("docker", "image", "rm", "--no-prune", f"{repository}:{tag}",
                       allow_failure=True) is None:
                    log(f"Could not remove release tag {tag}")

        dangling = run("docker", "image", "ls", "--no-trunc", "--quiet",
                       "--filter", "dangling=true", "--filter",
                       f"label=com.irummate.environment={self.environment}", allow_failure=True)
        for image in set((dangling or "").splitlines()) - kept:
            if run("docker", "image", "rm", "--no-prune", image, allow_failure=True) is None:
                log(f"Could not remove unused image {image}")

    def deploy(self):
        self.event("deploy_start")
        try:
            result = self.release()
        except (RuntimeError, OSError, subprocess.TimeoutExpired, ValueError) as error:
            self.event("deploy_failed", reason=type(error).__name__)
            raise
        return result

    def release(self):
        # Pull/config failures leave the running app untouched.
        self.compose_run(self.candidate, "config", "--quiet")
        previous = self.last_healthy()
        run("docker", "pull", self.candidate, timeout=300)
        expected = self.image_id(self.candidate)
        if not expected:
            raise RuntimeError("Pulled release image not found")
        self.check_logging()
        if self.environment == "test":
            self.compose_run(self.candidate, "up", "-d", "--no-recreate",
                             "--wait", "--wait-timeout", "60", "postgres", timeout=100)

        log(f"DEPLOY START: {self.environment} {self.candidate}")
        try:
            self.start_app(self.candidate)
            self.wait_ready(expected)
            self.refresh_proxy(self.candidate)
            if not self.ready(expected):
                raise RuntimeError("App became unavailable after proxy reload")
            if previous and previous != expected:
                self.tag(previous, self.backup)
            self.tag(expected, self.current)
            self.tag(expected, self.channel)
        except (RuntimeError, OSError, subprocess.TimeoutExpired) as error:
            log(f"DEPLOY FAILED: {error}")
            self.event("deploy_failed", reason=type(error).__name__)
            self.save_failure_log("deploy")
            self.restore(previous)
            # 복구 성공 여부와 관계없이 새 릴리스의 배포 실패를 CI에 전달한다.
            return 1

        self.event("deploy_success")
        log(f"DEPLOY SUCCESS: {expected}")
        try:
            self.cleanup()
        except (RuntimeError, OSError, subprocess.TimeoutExpired) as error:
            log(f"IMAGE CLEANUP WARNING: {error}")
        return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("environment", choices=ENVIRONMENTS)
    parser.add_argument("sha")
    args = parser.parse_args()
    try:
        os.chdir(Path(__file__).resolve().parents[2])
        return Deployment(args.environment, args.sha).deploy()
    except (ValueError, RuntimeError, OSError, subprocess.TimeoutExpired) as error:
        log(f"DEPLOY FAILED: {error}")
        return 1


if __name__ == "__main__":
    sys.exit(main())
