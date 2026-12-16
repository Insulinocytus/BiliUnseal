# AGENTS.md

## Code comments

Comment sparingly: only non-trivial logic, functions whose arguments aren't self-explanatory, and classes and their members.

## Agent skills

### Issue tracker

Issues live in Forgejo Issues at `git.forever17.me/insulin/BiliUnseal`, accessed via the REST API with `curl`. See `docs/agents/issue-tracker.md`.

### Triage labels

Default vocabulary: `needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: `GLOSSARY.md` and `docs/adr/` at the repo root. See `docs/agents/domain.md`.
