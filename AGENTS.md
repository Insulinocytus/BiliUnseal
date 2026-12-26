# AGENTS.md

## Code comments

Comment sparingly: only non-trivial logic, functions whose arguments aren't self-explanatory, and classes and their members.

## Setup

Run `git config core.hooksPath .githooks` once per clone; the pre-commit hook runs the unit tests.

## Device

On-device debugging and acceptance: `scripts/device/dev.sh` (no args prints usage). Host rewrite points, and how to re-decompile the host after an update: `docs/research/`.

Before changing the whitelist in `TargetedSpoof.kt`, **probe** the target page: it may call a different interface than its name suggests, and anonymous requests cannot tell you which. Build with `fnox exec -- ./gradlew :app:assembleRelease -Pprobe`, install, `dev.sh log-mark`, open the page, `dev.sh probe`.

Acceptance samples are **perishable**: the server can unhide a video or dynamic within days, so every ID in docs, issues, and past sessions is history. For each acceptance run, pick a sample that is hidden today and A/B it in the same session: hidden under `android_i`, visible under the spoofed identity. If the `android_i` side shows it too, the sample has expired; pick another. Find one with `scripts/hidden-dynamics.py <UP mid>`; for hidden videos, see `docs/research/0005-rewrite-points-6.10.0.md` §10.

## Agent skills

### Issue tracker

Issues live in Forgejo Issues at `git.forever17.me/insulin/BiliUnseal`, accessed via the REST API with `curl`. See `docs/agents/issue-tracker.md`.

### Triage labels

Default vocabulary: `needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: `GLOSSARY.md` and `docs/adr/` at the repo root. See `docs/agents/domain.md`.
