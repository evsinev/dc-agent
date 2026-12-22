---
title: Rollouts
description: Update a group of apps from one YAML file — preview, run, history, and one-off links.
sidebar:
  order: 4
---

A **rollout** updates several apps of [`dc-operator`](/dc-agent/tools/dc-operator/) in a given order:
write files, restart the service, make sure a new process stays up, go on to the next host. It is a
YAML file in `rollouts/` of the config repository, next to `apps/` and `tasks/`, or a one-off YAML
that is pasted or opened by a link.

Nothing runs without a preview: the operator checks every app, shows what will change and what each
step will do, and waits for **Run**. Agents need no update.

## Format

```yaml title="rollouts/deploy-agents.yaml"
title: deploy-agent 1.4.2
defaults:
  activate: HANGUP
  verify: { timeout: 2m, stable: 5s }
steps:
  - update: deploy-agent-stage
  - pause: "Look at the deploys on stage"
  - update: deploy-agent-prod-1
  - wait: 30s
  - update: deploy-agent-prod-2
```

| Key | Required | Meaning |
| --- | --- | --- |
| `title` | yes | One line, up to 200 characters |
| `requires.commit` | no | 7–40 hex digits. The rollout runs only when this commit of the config repository is in the operator's working copy |
| `defaults` | no | `activate` and `verify` for all steps |
| `tasks.<task>` | no | `activate` and `verify` for apps of one task. The name is a directory in `tasks/` and must be used by a step |
| `steps` | yes | 1–200 steps, executed one after another |

A step has exactly one action:

| Step | What it does |
| --- | --- |
| `update: <app>` | Pushes the task of the app and activates it as `activate` says. Skipped when the host already matches the task and nothing waits for a restart. For a service that is stopped it only writes files, and a `start` must follow. One per app |
| `stop: <app>` | `svc -d`, then waits until there is no process |
| `start: <app>` | `svc -u`, then verifies the new process |
| `pause: "<text>"` | Waits for **Continue**; up to 1000 characters |
| `wait: <duration>` | Waits, `1s`–`60m` |

`<app>` is the name of a file in `apps/` without `.yaml`; its `taskType`, when
set, must be one of the `DOCKER` types.

`activate` (only for `update`) says how the running service gets the new files:

| Value | Signals | Use it when |
| --- | --- | --- |
| `HANGUP` | files, `svc -h` | The process exits on HUP and supervise starts it again |
| `TERMINATE` | files, `svc -t` | The process must be ended with TERM |
| `STOP_START` | `svc -d`, files, `svc -u` | Files must not change under a running process |
| `RELOAD` | files, `svc -h` | The **same** process rereads its files on HUP. Allowed only for changes inside `dirConfig` directories; not for a file there that is also mounted by itself, and not for a service with a `down` file: its agent cannot tell a process that is being stopped. For the same reason `start` is refused when such a service already runs |

`verify` says when a step is done:

| Key | Default | Meaning |
| --- | --- | --- |
| `stable` | none, must be set | The new process runs this long without being replaced, `2s`–`5m` |
| `timeout` | `2m` | All of it must happen within this time, `5s`–`15m`; longer than `stable` |

A setting of a step wins over `tasks`, `tasks` over `defaults`. There is no default for `activate`
and `verify.stable`: a rollout without them is refused.

Durations are written as `45s`, `2m` or `1m30s`. The file is at most 32 KiB. Unknown and repeated
keys are errors. The packed tasks of one rollout may take 64 MiB together. `verify.log` and `verify.http` do not exist yet: use a `pause` and look at the app.

### Several kinds of apps

```yaml title="rollouts/billing.yaml"
title: billing 2.1 with a new schema
requires: { commit: 3f2a91c }
defaults: { activate: HANGUP, verify: { stable: 10s } }
tasks:
  billing-api: { activate: STOP_START, verify: { timeout: 5m, stable: 30s } }
steps:
  - stop: billing-worker
  - update: billing-worker
  - update: billing-api-1
  - pause: "Check the payment page"
  - update: billing-api-2
  - start: billing-worker
```

## Preview and run

- The preview runs `DOCKER_CHECK` for every app and looks at every service. It writes nothing on the
  hosts and sends no signals; an agent may download artifacts of `fetchUrl` volumes for the check.
- **Run** executes the preview that is on the screen: the same files, the same hosts, the same
  settings. What a `fetchUrl` volume downloads is not a part of the preview: keep such URLs immutable.
  It is valid for 30 minutes and is used once. A new commit in the working copy makes it
  invalid.
- Right before a step the operator checks the app again. If the host or the service is not what the
  preview showed, the run stops before it changes anything.
- The first failure ends the run. Nothing is rolled back, and a stopped service is not started by
  itself. **Preview the rest** on the run page opens what is left as a one-off rollout with its own preview.
- A one-off rollout cut by a restart of the operator stays on the list until later runs have done every
  step it has not finished, or for a week.
- After a push the operator checks the app once more if the rollout starts it later: a start is refused
  when somebody has changed the files in between.
- A push from the App page is refused when the operator cannot write its note that a restart is needed.
- One rollout runs at a time. While it runs, `git pull` and manual push and signals for its services
  are refused.
- `run` counts as started while `docker run` is still pulling an image: `stable` proves that the
  process stays up, not that the app works. Put a `pause` after the first host.

### Statuses

| Status | Meaning |
| --- | --- |
| `OK` | Every host has answered, and an update would change nothing |
| `DRIFT` | An update would change files, "2 of 5" |
| `RESTART PENDING` | Files may be new, but no restart was confirmed after that; also after a push from the App page |
| `STOPPED BY ROLLOUT` | A rollout was stopping a service and has not started it again: it may be stopped |
| `RUNNING` | It runs right now |
| `ERROR` | An agent did not answer or answered something unknown |
| `INVALID` | The file has errors |

The two middle ones are kept by the operator in `ROLLOUT_RUNS_DIR`: agents cannot tell whether a
process is older than its files. A push from the App page followed by a signal from the Service page
is seen too; a restart made on the host itself is not.

## One-off rollouts

Paste a YAML on **Rollouts → One-off rollout**, or open a link with it:

```text
https://<operator>/dc-operator/rollouts/one-off#y=<base64url of the YAML, UTF-8, no padding>
```

The part after `#` stays in the browser and does not get into access logs. The link only opens a
preview; a person has to look and press **Run**. One-off runs have their own history.

```bash
printf '%s%s\n' 'https://operator.example.com/dc-operator/rollouts/one-off#y=' \
  "$(base64 < rollout.yaml | tr -d '\n=' | tr '+/' '-_')"
```

## Writing rollouts with an AI agent

Give the agent this page. It checks its work in a clone of the config repository, offline:

```bash
java -jar dc-operator.jar check-rollout --json                    # every file of rollouts/
java -jar dc-operator.jar check-rollout --json deploy-agents      # one of them
java -jar dc-operator.jar check-rollout --json - < rollout.yaml   # a one-off
```

| Option | Meaning |
| --- | --- |
| `--json` | Print the result as JSON |
| `--repo DIR` | The config repository; default `REPO_DIR` or the current directory |

Exit codes: `0` no problems, `1` there are problems, `2` wrong arguments.

```json
{
  "valid": false,
  "hostsChecked": false,
  "warnings": [],
  "rollouts": [
    {
      "file": "deploy-agents",
      "valid": false,
      "title": "deploy-agent 1.4.2",
      "problems": [
        { "line": 6, "message": "No app 'deploy-agent-stge' in apps/; similar: deploy-agent-stage" }
      ],
      "warnings": [],
      "steps": []
    }
  ]
}
```

All problems that can be found are reported at once; a missing `activate` or `stable` only when the file
itself has the right form. For a valid rollout `steps` holds the host, the service and the
merged settings of every step, and `oneOffPath` the path of its one-off link: add the address of the
operator in front of it.

`hostsChecked: false` is normal: host addresses live in `operator-config.yaml` together with agent
keys, so that file is only on the operator. Do not look for it and do not add it to the repository.
The preview checks the hosts.

`POST /dc-operator/api/rollout/validate` with `{"yaml": "..."}` answers the same for one YAML, against
the operator's own working copy and hosts.

## JSON API

All of them are `POST` with a JSON body under `/dc-operator/api/`:

| Path | Body | Purpose |
| --- | --- | --- |
| `rollout/list` | `{}` | Rollouts of the repository, the active run, what one-off runs left unfinished |
| `rollout/status/` | `{"name"}` | Status of one rollout; asks its agents |
| `rollout/validate` | `{"yaml"}` | Check a YAML without asking agents |
| `rollout/preview` | `{"name"}` or `{"yaml"}` | What would change; `previewId` for a run |
| `rollout/run` | `{"previewId"}` | Start |
| `rollout/run/view` | `{"runId"}` | State of a run |
| `rollout/run/continue` | `{"runId", "stepIndex"}` | Leave a pause |
| `rollout/run/stop` | `{"runId"}` | Stop; signals already sent stay sent |
| `rollout/run/resume` | `{"runId"}` | The rest of an unfinished run as YAML |
| `rollout/runs` | `{"name"}` or `{}` | History of a rollout, or of one-off runs |

`409` means that it is not possible now: another run, an expired preview, a changed repository.

## Parameters

| Parameter | Default | Meaning |
| --- | --- | --- |
| `REPO_ROLLOUTS_RELATIVE_DIR` | `rollouts` | Directory in the config repository; may be absent |
| `ROLLOUT_RUNS_DIR` | `./target/dc-operator-rollouts` | History and marks. Set it to a directory that survives restarts and updates of the operator |
| `ROLLOUT_RUNS_KEEP` | `200` | How many runs to keep, one-off ones and those from git counted apart |
