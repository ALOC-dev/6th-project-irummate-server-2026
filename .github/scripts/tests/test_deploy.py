import contextlib
import importlib.util
import io
import json
from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch

SCRIPTS = Path(__file__).resolve().parents[1]


def load(name, filename):
    spec = importlib.util.spec_from_file_location(name, SCRIPTS / filename)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


deploy = load("deploy", "deploy.py")
ssm = load("deploy_ssm", "deploy-ssm.py")
SHA = "a" * 40


class DeploymentTest(unittest.TestCase):
    def setUp(self):
        self.d = deploy.Deployment("test", SHA)
        self.previous = "sha256:old"
        self.new = "sha256:new"
        self.tags = {
            self.d.current: self.previous,
            self.d.backup: "sha256:older",
            self.d.channel: self.previous,
        }
        self.running = self.previous
        self.bad_images = set()
        self.legacy_images = set()
        self.pull_fails = False
        self.starts = []
        self.commands = []
        self.proxy_failure = set()
        self.tick = 0
        self.output = io.StringIO()
        self.saved_logs = []
        for patcher in (
            patch.object(deploy.logs, "record"),
            patch.object(deploy.logs, "check_space"),
            patch.object(deploy.Deployment, "save_failure_log",
                         lambda d, stage: self.saved_logs.append((stage, self.running))),
            patch.object(deploy, "run", side_effect=self.fake_run),
            patch.object(deploy.time, "sleep"),
            patch.object(deploy.time, "monotonic", side_effect=self.clock),
            contextlib.redirect_stdout(self.output),
        ):
            self.enterContext(patcher)

    def clock(self):
        self.tick += 5
        return self.tick

    def fake_run(self, *command, env=None, allow_failure=False, timeout=180):
        self.commands.append(command)
        if command[:2] == ("docker", "run"):
            env_name = "prod" if ":prod-" in command[-3] else "test"
            self.assertIn(f"type=bind,src=/var/log/irummate/{env_name}/events,dst=/events", command)
            return ""
        if command[:2] == ("docker", "pull"):
            if self.pull_fails:
                raise RuntimeError("pull failed")
            self.tags[command[-1]] = self.new
            return ""

        if command[:3] == ("docker", "image", "inspect"):
            image = self.tags.get(command[-1], command[-1] if command[-1].startswith("sha256:") else None)
            if ".Config.Healthcheck" in command[4]:
                return "none" if image in self.legacy_images else "yes"
            return image

        if command[:3] == ("docker", "image", "tag"):
            self.tags[command[-1]] = self.tags.get(command[-2], command[-2])
            return ""

        if command[:3] == ("docker", "container", "inspect"):
            if ".State.Running" in command[4]:
                return self.running
            if command[4].startswith("{{if .State.Health}}"):
                if self.running in self.legacy_images:
                    return "none"
                return "unhealthy" if self.running in self.bad_images else "healthy"
            return "running"

        if command[0] == "curl":
            url = command[-1]
            if not self.running:
                return None
            if url.startswith("https://") and self.running in self.proxy_failure:
                return "502"
            if url.endswith("readiness") and self.running in self.legacy_images:
                return "404"
            return "503" if self.running in self.bad_images else "200"

        if command[:2] == ("docker", "compose"):
            if "up" in command and command[-1] == "app":
                self.running = self.tags[env["APP_IMAGE"]]
                self.starts.append(self.running)
                self.assertIn("--pull", command)
                self.assertIn("never", command)
                self.assertIn("--no-deps", command)
            return ""

        if command[:3] == ("docker", "image", "ls"):
            if "dangling=true" in command:
                return ""
            return "\n".join(f"{ref.rsplit(':', 1)[0]} {ref.rsplit(':', 1)[1]} {image}"
                             for ref, image in self.tags.items())

        if command[:3] == ("docker", "image", "rm"):
            self.tags.pop(command[-1], None)
            return ""

        self.fail(f"Unexpected command: {command}")

    def test_success_rotates_and_cleans_only_own_stale_release_tags(self):
        stale = deploy.REPOSITORY + ":test-" + "b" * 40
        other = deploy.REPOSITORY + ":prod-" + "c" * 40
        old_release = deploy.REPOSITORY + ":test-" + "d" * 40
        self.tags.update({stale: "sha256:stale", other: "sha256:prod", old_release: self.previous})

        self.assertEqual(self.d.deploy(), 0)
        self.assertEqual(self.starts, [self.new])
        self.assertEqual(self.tags[self.d.current], self.new)
        self.assertEqual(self.tags[self.d.backup], self.previous)
        self.assertEqual(self.tags[self.d.channel], self.new)
        self.assertNotIn(stale, self.tags)
        self.assertIn(other, self.tags)
        self.assertIn(old_release, self.tags)
        self.assertIn(self.d.candidate, self.tags)
        self.assertIn("DEPLOY SUCCESS", self.output.getvalue())

    def test_failed_readiness_restores_current_but_returns_failure(self):
        self.bad_images.add(self.new)
        self.assertEqual(self.d.deploy(), 1)
        self.assertEqual(self.starts, [self.new, self.previous])
        self.assertEqual(self.saved_logs, [("deploy", self.new)])
        self.assertEqual(self.running, self.previous)
        self.assertEqual(self.tags[self.d.current], self.previous)
        self.assertEqual(self.tags[self.d.backup], "sha256:older")
        self.assertEqual(self.tags[self.d.channel], self.previous)
        self.assertIn("ROLLBACK SUCCESS", self.output.getvalue())
        self.assertEqual([c.args[1] for c in deploy.logs.record.call_args_list],
                         ["deploy_start", "deploy_failed", "rollback_start", "rollback_success"])

    def test_https_failure_also_rolls_back(self):
        self.proxy_failure.add(self.new)
        self.assertEqual(self.d.deploy(), 1)
        self.assertEqual(self.running, self.previous)
        self.assertIn("ROLLBACK SUCCESS", self.output.getvalue())
        self.assertEqual([c.args[1] for c in deploy.logs.record.call_args_list],
                         ["deploy_start", "deploy_failed", "rollback_start", "rollback_success"])

    def test_rollback_failure_is_reported(self):
        self.bad_images.update((self.new, self.previous))
        self.assertEqual(self.d.deploy(), 1)
        self.assertIn("ROLLBACK FAILED", self.output.getvalue())
        self.assertEqual(self.saved_logs, [("deploy", self.new), ("rollback", self.previous)])

    def test_first_deploy_failure_without_previous_image(self):
        self.tags.clear()
        self.running = None
        self.bad_images.add(self.new)
        self.assertEqual(self.d.deploy(), 1)
        self.assertEqual(self.starts, [self.new])
        self.assertNotIn(self.d.current, self.tags)
        self.assertIn("ROLLBACK UNAVAILABLE", self.output.getvalue())

    def test_legacy_image_can_be_seeded_and_restored(self):
        self.tags.clear()
        self.legacy_images.add(self.previous)
        self.bad_images.add(self.new)
        self.assertEqual(self.d.deploy(), 1)
        self.assertEqual(self.running, self.previous)
        self.assertEqual(self.tags[self.d.current], self.previous)
        self.assertIn("ROLLBACK SUCCESS", self.output.getvalue())
        self.assertEqual([c.args[1] for c in deploy.logs.record.call_args_list],
                         ["deploy_start", "deploy_failed", "rollback_start", "rollback_success"])

    def test_legacy_fallback_disallowed_for_candidate(self):
        self.legacy_images.add(self.new)
        self.assertEqual(self.d.deploy(), 1)
        self.assertEqual(self.running, self.previous)

    def test_log_preflight_failure_leaves_healthy_app_running(self):
        deploy.logs.check_space.side_effect = RuntimeError("not writable")
        with self.assertRaises(RuntimeError):
            self.d.deploy()
        self.assertEqual(self.starts, [])
        self.assertEqual([c.args[1] for c in deploy.logs.record.call_args_list], ["deploy_start", "deploy_failed"])

    def test_failed_pull_never_replaces_running_app(self):
        self.pull_fails = True
        with self.assertRaises(RuntimeError):
            self.d.deploy()
        self.assertEqual(self.starts, [])
        self.assertEqual(self.running, self.previous)

    def test_recorded_current_takes_priority_over_unverified_running_image(self):
        self.running = "sha256:unverified"
        self.bad_images.add(self.new)
        self.assertEqual(self.d.deploy(), 1)
        self.assertEqual(self.running, self.previous)

    def test_wrong_running_image_is_never_accepted(self):
        self.assertFalse(self.d.ready(self.new))
        self.assertFalse(any(command[0] == "curl" for command in self.commands))

    def test_production_does_not_start_test_database(self):
        self.d = deploy.Deployment("prod", SHA)
        self.tags = {self.d.current: self.previous}
        self.assertEqual(self.d.deploy(), 0)
        self.assertFalse(any("postgres" in command for command in self.commands))
        self.assertEqual(self.d.current, deploy.REPOSITORY + ":prod-current")


class SsmCommandTest(unittest.TestCase):
    def test_uses_same_commit_for_checkout_and_image(self):
        for environment, branch in ssm.BRANCHES.items():
            command = ssm.remote_command(environment, SHA)
            self.assertIn(f"git fetch origin {branch}", command)
            self.assertIn(f"git switch {branch}", command)
            self.assertIn(f"git merge --ff-only {SHA}", command)
            self.assertIn(f"python3 .github/scripts/deploy.py {environment} {SHA}", command)
            self.assertIn(f".irummate-{environment}-deploy.lock", command)
            self.assertIn(f"/var/log/irummate/{environment}/events", command)
            self.assertIn(f"systemctl enable --now irummate-logs-{environment}.timer", command)
            self.assertIn("User=ubuntu", command)
            subprocess.run(["sh", "-n"], input=command, text=True, check=True)

    def test_ssm_waits_for_terminal_status_and_reports_rollback_as_failed(self):
        env = {"GITHUB_SHA": SHA, "GITHUB_REF": "refs/heads/test",
               "DEPLOY_INSTANCE_ID": "i-0123456789abcdef0"}
        responses = [
            subprocess.CompletedProcess([], 0, json.dumps({"Command": {"CommandId": "id"}}), ""),
            subprocess.CompletedProcess([], 1, "", "InvocationDoesNotExist"),
            subprocess.CompletedProcess([], 0, json.dumps({"Status": "InProgress"}), ""),
            subprocess.CompletedProcess([], 0, json.dumps({
                "Status": "Failed", "StandardOutputContent": "ROLLBACK SUCCESS",
                "StandardErrorContent": "",
            }), ""),
        ]
        output = io.StringIO()
        with patch.object(ssm.sys, "argv", ["deploy-ssm.py", "test"]), \
                patch.dict(ssm.os.environ, env), \
                patch.object(ssm, "aws", side_effect=responses) as aws, \
                patch.object(ssm.time, "sleep"), \
                contextlib.redirect_stdout(output), contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(ssm.main(), 1)
            self.assertEqual(aws.call_count, 4)
        self.assertIn("ROLLBACK SUCCESS", output.getvalue())

    def test_rejects_arbitrary_commit_expressions(self):
        with self.assertRaises(ValueError):
            ssm.remote_command("test", "main; echo bad")


if __name__ == "__main__":
    unittest.main()
