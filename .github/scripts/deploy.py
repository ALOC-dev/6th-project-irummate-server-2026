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

    def diagnostics(self, stage):
        # 앱 로그 본문은 사용자 정보가 포함될 수 있으므로 EC2에서만 확인한다.
        try:
            state = run("docker", "container", "inspect", "--format",
                    '{{.State.Status}} exit={{.State.ExitCode}} oom={{.State.OOMKilled}} '
                    'restarts={{.RestartCount}} health={{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}',
                    self.container, allow_failure=True, timeout=10)
        except (OSError, subprocess.TimeoutExpired):
            state = None
        log(f"Container state: {state or 'unavailable'}")
        self.save_failure_log(stage)

    def save_failure_log(self, stage):
        # 재생성하면 이전 컨테이너의 로그가 사라지므로 복구 전에 EC2에 보관한다.
        try:
            directory = Path.home() / ".local" / "state" / "irummate" / self.environment
            directory.mkdir(parents=True, exist_ok=True, mode=0o700)
            directory.chmod(0o700)
            stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
            path = directory / f"failed-{stage}-{stamp}.log"
            fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "w") as stream:
                stream.write(f"{stage}: {self.container} {stamp}\n")
                stream.flush()
                subprocess.run(["docker", "logs", "--timestamps", "--tail", "200", self.container],
                               stdout=stream, stderr=subprocess.STDOUT, timeout=15)
            log(f"Failed container log saved on EC2: {path}")
            logs = sorted(directory.glob("failed-*.log"), key=lambda item: item.stat().st_mtime, reverse=True)
            for expired in logs[5:]:
                expired.unlink()
        except (OSError, subprocess.TimeoutExpired) as error:
            log(f"Could not save failed container log: {type(error).__name__}")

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
            log("ROLLBACK UNAVAILABLE: no previous healthy image (first deployment)")
            return
        log(f"ROLLBACK START: {previous}")
        try:
            self.tag(previous, self.current)
            self.start_app(self.current)
            self.wait_ready(previous, legacy=True)
            self.refresh_proxy(self.current)
            self.tag(previous, self.channel)
        except (RuntimeError, OSError, subprocess.TimeoutExpired) as error:
            log(f"ROLLBACK FAILED: {error}")
            self.diagnostics("rollback")
        else:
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
        # Pull/config failures leave the running app untouched.
        self.compose_run(self.candidate, "config", "--quiet")
        previous = self.last_healthy()
        run("docker", "pull", self.candidate, timeout=300)
        expected = self.image_id(self.candidate)
        if not expected:
            raise RuntimeError("Pulled release image not found")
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
            self.diagnostics("deploy")
            self.restore(previous)
            # 복구 성공 여부와 관계없이 새 릴리스의 배포 실패를 CI에 전달한다.
            return 1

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
