"""EC2 전용 보관 정책. 배포와 같은 환경별 flock 아래 ubuntu 계정으로 실행한다."""
import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import shutil
import subprocess
import time

MIB = 1024 * 1024
ROOT = Path("/var/log/irummate")
# days, events / access / deploy MiB, 총 예산 MiB, 컨테이너 접두사
POLICY = {
    "test": (7, {"events": 240, "access": 160, "deploy": 16}, 512, "irummate-test"),
    "prod": (30, {"events": 1024, "access": 768, "deploy": 32}, 2048, "irummate"),
}


def archive_due(path, limit, now):
    if not path.exists():
        return False
    info = path.stat()
    return info.st_size >= limit or (info.st_size > 0 and info.st_mtime // 86400 < now // 86400)


def record(environment, event, **fields):
    """배포·호스트 진단에는 미리 정한 필드만 전달한다. 기록 장애가 롤백을 막지 않는다."""
    directory = ROOT / environment / "deploy"
    path = directory / "deploy.jsonl"
    try:
        if archive_due(path, MIB, time.time()):
            path.rename(directory / f"deploy-{time.time_ns()}.jsonl")
        row = dict(ts=datetime.now(timezone.utc).isoformat(), env=environment, event=event, **fields)
        with path.open("a", encoding="utf-8") as stream:
            stream.write(json.dumps(row, separators=(",", ":")) + "\n")
        return True
    except OSError:
        print("Cannot write local deployment log", flush=True)
        return False


def check_space(environment):
    root = ROOT / environment
    for name in POLICY[environment][1]:
        directory = root / name
        if directory.is_symlink() or not directory.is_dir() or not os.access(directory, os.W_OK | os.X_OK):
            raise RuntimeError("Expected writable log directory for " + name)
    usage = shutil.disk_usage(root)
    used = sum(path.stat().st_size for path in root.glob("*/*.jsonl") if not path.is_symlink())
    if usage.free + used < POLICY[environment][2] * MIB or usage.used >= usage.total * 0.90:
        raise RuntimeError("Insufficient disk space for deployment and local logs")


def prune(directory, pattern, keep_bytes, days, now, max_files=None):
    archives = [p for p in directory.glob(pattern) if not p.is_symlink() and p.is_file()]
    archives.sort(key=lambda p: p.stat().st_mtime, reverse=True)
    for i, path in enumerate(archives):
        info = path.stat()
        keep_bytes -= info.st_size
        if (keep_bytes < 0 or info.st_mtime < now - days * 86400
                or (max_files is not None and (i >= max_files or info.st_size > MIB))):
            path.unlink()


def prune_failures(environment, now):
    directory = Path.home() / ".local" / "state" / "irummate" / environment
    prune(directory, "failed-*.log", 5 * MIB, 7, now, max_files=5)


def reopen_access(directory, container, now):
    active = directory / "access.jsonl"
    pending = directory / "access.pending"
    if not pending.exists():
        if not archive_due(active, 16 * MIB, now):
            return True
        active.rename(pending)
    # 컨테이너의 PID 1은 셸이다. nginx 마스터에 직접 reopen을 요청한다.
    # 실패한 파일은 정리 대상에 넣지 않고 다음 점검 때 재시도한다.
    try:
        subprocess.run(["docker", "exec", container, "nginx", "-s", "reopen"],
                       check=True, timeout=10, capture_output=True)
        for _ in range(20):
            if active.exists():
                pending.rename(directory / f"access-{time.time_ns()}.jsonl")
                return True
            time.sleep(0.1)
    except (OSError, subprocess.SubprocessError):
        pass
    return False


def container_state(container):
    template = ("{{.State.Status}} {{.State.ExitCode}} {{.State.OOMKilled}} {{.RestartCount}} "
                "{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}")
    try:
        result = subprocess.run(["docker", "container", "inspect", "--format", template, container],
                                check=True, capture_output=True, text=True, timeout=10)
        status, code, oom, restarts, health = result.stdout.split()
        return dict(status=status, exit=int(code), oom=oom == "true", restarts=int(restarts), health=health)
    except (OSError, ValueError, subprocess.SubprocessError):
        return {"status": "unavailable"}


def maintain(environment):
    days, limits, _, prefix = POLICY[environment]
    root = ROOT / environment
    now = time.time()
    disk = shutil.disk_usage(root)
    level = max(threshold for threshold in (0, 80, 85, 90) if disk.used * 100 >= threshold * disk.total)
    flag = root / "events" / ".reduce"
    if level >= 90:
        if not flag.exists():
            flag.touch(exist_ok=False)
    else:
        flag.unlink(missing_ok=True)
    reopened = reopen_access(root / "access", prefix + "-nginx", now)
    for kind, limit in limits.items():
        directory = root / kind
        budget = 0 if kind == "access" and level >= 85 else limit * MIB
        prune(directory, f"{kind}-*.jsonl", budget, days, now)
    prune_failures(environment, now)

    app_file = root / "events" / "events.jsonl"
    state = dict(diskThreshold=level, accessReopen=reopened, app=container_state(prefix + "-app"),
                 nginx=container_state(prefix + "-nginx"), accessPresent=(root / "access" / "access.jsonl").is_file(),
                 eventsStale=not app_file.exists() or now - app_file.stat().st_mtime > 600)
    status = root / "deploy" / ".status"
    current = json.dumps(state, sort_keys=True)
    if not status.exists() or status.read_text() != current:
        if record(environment, "host_change", **state):
            status.write_text(current)
        if level or not reopened or state["eventsStale"]:
            print(f"{environment} logging warning: disk threshold {level}, check local host_change event")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("environment", choices=POLICY)
    maintain(parser.parse_args().environment)
