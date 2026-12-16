# Issue tracker: Forgejo

Issues and specs for this repo live as Forgejo issues at https://git.forever17.me/insulin/BiliUnseal. Call the REST API with `curl` + `jq` (see the `forgejo-api` skill).

## Setup

```sh
API=https://git.forever17.me/api/v1
R=repos/insulin/BiliUnseal
auth=(-H "Authorization: token $FORGEJO_TOKEN" -H 'Content-Type: application/json')
```

`FORGEJO_TOKEN` comes from fnox. Build JSON bodies with `jq -n --arg` so Markdown quotes and newlines survive.

## Conventions

- **Create an issue**: `curl -sS --fail-with-body "${auth[@]}" -X POST "$API/$R/issues" -d "$(jq -n --arg t "$TITLE" --arg b "$BODY" '{title:$t, body:$b}')"`. Labels can be added afterwards (see below).
- **Read an issue**: `curl -sS "${auth[@]}" "$API/$R/issues/<n>" | jq '{number, title, body, state, labels: [.labels[].name]}'`, plus comments from `"$API/$R/issues/<n>/comments" | jq '[.[].body]'`.
- **List issues**: `curl -sS "${auth[@]}" "$API/$R/issues?type=issues&state=open&limit=50&labels=<a,b>" | jq '[.[] | {number, title, labels: [.labels[].name]}]'`. Always pass `type=issues`, or PRs are included. Follow `Link: rel="next"` to page.
- **Parent / child**: Forgejo has no sub-issues. Put `Part of #<parent>` on the first line of the child body, and list the children as a task list (`- [ ] #<n>`) in the parent body.
- **Blocking**: Forgejo's native issue dependencies. Add an edge with `curl -sS "${auth[@]}" -X POST "$API/$R/issues/<child>/dependencies" -d '{"owner":"insulin","repo":"BiliUnseal","index":<blocker>}'`. A ticket is unblocked when every blocker is closed.
- **Count open blockers**: `curl -sS "${auth[@]}" "$API/$R/issues/<n>/dependencies" | jq '[.[] | select(.state == "open")] | length'` (0 means startable).
- **Comment on an issue**: `curl -sS "${auth[@]}" -X POST "$API/$R/issues/<n>/comments" -d "$(jq -n --arg b "$BODY" '{body:$b}')"`.
- **Apply / remove labels**: `curl -sS "${auth[@]}" -X POST "$API/$R/issues/<n>/labels" -d '{"labels":["<name>"]}'` / `curl -sS "${auth[@]}" -X DELETE "$API/$R/issues/<n>/labels/<name>"`. Names work in place of IDs.
- **Close**: post the explanation as a comment first, then `curl -sS "${auth[@]}" -X PATCH "$API/$R/issues/<n>" -d '{"state":"closed"}'`.

## Pull requests as a triage surface

**PRs as a request surface: no.** _(Set to `yes` if this repo treats external PRs as feature requests; `/triage` reads this flag.)_

When set to `yes`, PRs run through the same labels and states as issues. PRs share the issue number space, so comments, labels and closing use the `issues/<n>` endpoints above; read the diff with `GET $API/$R/pulls/<n>.diff`, and list open PRs with `GET $API/$R/pulls?state=open`.

## When a skill says "publish to the issue tracker"

Create a Forgejo issue.

## When a skill says "fetch the relevant ticket"

Read it as in **Read an issue** above.

## Wayfinding operations

Used by `/wayfinder`. The **map** is a single issue with **child** issues as tickets.

- **Map**: a single issue labelled `wayfinder:map`, holding the Notes / Decisions-so-far / Fog body.
- **Child ticket**: an issue with `Part of #<map>` on its first line, listed in the map body's task list. Labels: `wayfinder:<type>` (`research`/`prototype`/`grilling`/`task`). Once claimed, the ticket is assigned to the driving dev.
- **Blocking**: see **Blocking** under Conventions.
- **Frontier query**: walk the map's task list in order; the first child that is open, has no assignee, and has 0 open blockers wins.
- **Claim**: `curl -sS "${auth[@]}" -X PATCH "$API/$R/issues/<n>" -d '{"assignees":["insulin"]}'`, the session's first write.
- **Resolve**: comment the answer, close the issue, then append a context pointer (gist + link) to the map's Decisions-so-far.
