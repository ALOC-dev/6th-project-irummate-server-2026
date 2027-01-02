import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

SCRIPTS = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("log_maintenance", SCRIPTS / "log_maintenance.py")
logs = importlib.util.module_from_spec(spec)
spec.loader.exec_module(logs)


class LogMaintenanceTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch.object(logs, "ROOT", self.root))
        self.enterContext(patch.object(Path, "home", return_value=self.root))
        for env in logs.POLICY:
            for name in logs.POLICY[env][1]:
                (self.root / env / name).mkdir(parents=True)
        self.test = self.root / "test"
        self.container_state = logs.container_state
        self.enterContext(patch.object(logs, "container_state", return_value={"health": "healthy"}))
        self.enterContext(patch.object(logs.shutil, "disk_usage", return_value=self.disk(60)))

    @staticmethod
    def disk(percent):
        unit = 100 * logs.MIB
        return SimpleNamespace(total=100 * unit, used=percent * unit, free=(100 - percent) * unit)

    def test_rollover_before_prune_and_environment_isolation(self):
        old = self.test / "events/events-closed.jsonl"
        active = self.test / "events/events.jsonl"
        prod = self.root / "prod/events/events-closed.jsonl"
        for file in (old, active, prod):
            file.write_text("marker")
            os.utime(file, (1, 1))
        logs.maintain("test")
        logs.maintain("test")
        self.assertFalse(old.exists())
        self.assertTrue(active.exists())
        self.assertTrue(prod.exists())
        changes = (self.test / "deploy/deploy.jsonl").read_text().splitlines()
        self.assertEqual(len(changes), 1)
        self.assertTrue(json.loads(changes[0])["eventsStale"])

    def test_does_not_mark_a_failed_host_write_as_delivered(self):
        with patch.object(logs, "record", return_value=False):
            logs.maintain("test")
        self.assertFalse((self.test / "deploy/.status").exists())
        logs.maintain("test")
        self.assertTrue((self.test / "deploy/.status").exists())

    def test_failed_reopen_protects_open_file_and_retries(self):
        access = self.test / "access"
        current = access / "access.jsonl"
        current.write_text("original")
        os.utime(current, (1, 1))
        with patch.object(logs.subprocess, "run", side_effect=OSError()):
            logs.maintain("test")
        self.assertEqual((access / "access.pending").read_text(), "original")

        def reopened(command, **kwargs):
            self.assertEqual(command, ["docker", "exec", "irummate-test-nginx", "nginx", "-s", "reopen"])
            current.write_text("new")

        with patch.object(logs.subprocess, "run", side_effect=reopened):
            self.assertTrue(logs.reopen_access(access, "irummate-test-nginx", time.time()))
        self.assertEqual(current.read_text(), "new")
        self.assertEqual(next(access.glob("access-*.jsonl")).read_text(), "original")

    def test_pressure_removes_only_access_archives_and_recovers(self):
        for kind in ("access", "events"):
            (self.test / kind / f"{kind}-previous.jsonl").write_text("marker")
            (self.test / kind / f"{kind}.jsonl").write_text("marker")
        logs.shutil.disk_usage.return_value = self.disk(90)
        with self.assertRaises(RuntimeError):
            logs.check_space("test")
        logs.maintain("test")
        self.assertTrue((self.test / "events/.reduce").exists())
        self.assertTrue((self.test / "events/events-previous.jsonl").exists())
        self.assertFalse((self.test / "access/access-previous.jsonl").exists())
        self.assertTrue((self.test / "access/access.jsonl").exists())
        logs.shutil.disk_usage.return_value = self.disk(60)
        logs.maintain("test")
        self.assertFalse((self.test / "events/.reduce").exists())
        logs.check_space("test")

    def test_deploy_rotates_and_prunes_oldest_first(self):
        directory = self.test / "deploy"
        active = directory / "deploy.jsonl"
        active.write_bytes(b"a" * logs.MIB)
        logs.record("test", "deploy_start", build="a" * 40)
        self.assertEqual(json.loads(active.read_text())["event"], "deploy_start")
        new = directory / "deploy-new.jsonl"
        new.write_bytes(b"new")
        os.utime(new, (time.time() + 1,) * 2)
        logs.prune(directory, "deploy-*.jsonl", 3, 7, time.time())
        self.assertEqual(set(directory.iterdir()), {active, new})

    def test_docker_state_never_stores_inspect_body(self):
        output = subprocess.CompletedProcess([], 0, "running 0 true 3 healthy\n", "")
        with patch.object(logs.subprocess, "run", return_value=output) as run:
            state = self.container_state("irummate-test-app")
            self.assertEqual(state, dict(status="running", exit=0, oom=True, restarts=3, health="healthy"))
            self.assertIn("--format", run.call_args.args[0])
