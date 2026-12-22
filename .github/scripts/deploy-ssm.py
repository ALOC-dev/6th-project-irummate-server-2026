#!/usr/bin/env python3
"""Send a branch-specific deployment to EC2 and wait for deployment or rollback."""

import argparse
import json
import os
import re
import shlex
import subprocess
import sys
import time

BRANCHES = {"test": "test", "prod": "main"}


def remote_command(environment, sha):
    branch = BRANCHES[environment]
    if not re.fullmatch(r"[0-9a-f]{40}", sha):
        raise ValueError("Expected full commit SHA")
    commands = [
        "cd /home/ubuntu/irummate-server",
        "git diff --quiet",
        "git diff --cached --quiet",
        f"git fetch origin {branch}",
        f'test "$(git rev-parse FETCH_HEAD)" = {sha}',
        f"git switch {branch}",
        f"git merge --ff-only {sha}",
        f'test "$(git rev-parse HEAD)" = {sha}',
        f"python3 .github/scripts/deploy.py {environment} {sha}",
    ]
    command = " && ".join(commands)
    return (f"sudo -u ubuntu flock -w 60 /home/ubuntu/.irummate-{environment}-deploy.lock "
            f"bash -c {shlex.quote(command)}")


def aws(*args):
    return subprocess.run(["aws", "ssm", *args, "--output", "json", "--no-cli-pager"],
                          text=True, capture_output=True, timeout=50)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("environment", choices=BRANCHES)
    args = parser.parse_args()
    environment = args.environment
    sha = os.environ["GITHUB_SHA"]
    instance = os.environ["DEPLOY_INSTANCE_ID"]
    if os.environ["GITHUB_REF"] != f"refs/heads/{BRANCHES[environment]}":
        raise ValueError("Wrong deployment branch")
    if not re.fullmatch(r"i-[0-9a-f]+", instance):
        raise ValueError("Target EC2 instance ID is missing or invalid")

    result = aws("send-command", "--instance-ids", instance,
                 "--document-name", "AWS-RunShellScript", "--timeout-seconds", "120",
                 "--comment", f"Deploy {environment} {sha}",
                 "--parameters", json.dumps({"commands": [remote_command(environment, sha)],
                                             "executionTimeout": ["1500"]}))
    if result.returncode:
        raise RuntimeError(result.stderr.strip())
    command_id = json.loads(result.stdout)["Command"]["CommandId"]
    print(f"SSM Command ID: {command_id}", flush=True)

    # The default AWS CLI waiter expires in about 100 seconds. Wait through rollback as well.
    deadline = time.monotonic() + 1680
    previous = None
    while time.monotonic() < deadline:
        try:
            result = aws("get-command-invocation", "--command-id", command_id,
                         "--instance-id", instance)
        except subprocess.TimeoutExpired:
            print("SSM status lookup timed out; retrying", flush=True)
            time.sleep(5)
            continue
        if result.returncode:
            if "InvocationDoesNotExist" not in result.stderr:
                print("SSM status lookup failed; retrying", flush=True)
            time.sleep(5)
            continue
        invocation = json.loads(result.stdout)
        status = invocation["Status"]
        if previous != status:
            print(f"SSM status: {status}", flush=True)
            previous = status
        if status not in {"Pending", "InProgress", "Delayed", "Cancelling"}:
            print(invocation.get("StandardOutputContent", ""), flush=True)
            print(invocation.get("StandardErrorContent", ""), file=sys.stderr, flush=True)
            return 0 if status == "Success" else 1
        time.sleep(5)

    print(f"SSM wait timed out: inspect command {command_id} in AWS Systems Manager", file=sys.stderr)
    return 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (KeyError, ValueError, RuntimeError, OSError, subprocess.TimeoutExpired) as error:
        print(f"Deployment command failed: {error}", file=sys.stderr)
        sys.exit(1)
