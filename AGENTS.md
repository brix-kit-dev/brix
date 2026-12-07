# Brix Architecture Context

These instructions apply to every analysis, design, documentation, and code task in this repository. The canonical architecture control plane is owned by the sibling `brix-enterprise` repository; local runtime-shell notes are implementation evidence, not an architecture SSoT.

## Mandatory preflight

Before analyzing or changing files:

1. Resolve the sibling control plane at `../brix-enterprise/docs/architecture-baselines.lock.yaml`.
2. Run `python3 ../brix-enterprise/scripts/validate_architecture_baseline.py --repo-root ../brix-enterprise --require-active --check-instructions`.
3. Read the `ACTIVE` root blueprint and every task-relevant `ACTIVE` specialized blueprint listed in that lock.
4. State the selected versions before conclusions or edits. Use the declaration: `已读取并校验当前仓库架构基线`.

If the sibling repository or control plane is unavailable, stop. Do not fall back to chat history, a copied summary, local historical notes, or internal memory. Never claim `AI 内部记忆已更新`.

## Authority and stop rules

- Only `ACTIVE` records may guide new code.
- `CANDIDATE`, `SUPERSEDED`, `ARCHIVED`, and all documents under `docs/archived/` are non-guiding.
- Authority order is the active root blueprint, applicable active specialized blueprints, then plans and code evidence.
- `rebaseRequired=true` blocks claims of `Implementation Accepted` or `GA`; disclose it when relevant.
- On a missing baseline, validation failure, hash mismatch, ambiguous domain, version conflict, inheritance conflict, or SSoT conflict: `停止施工`, stop before editing, and report it.

Frontend work requires the active `frontend` blueprint. Platform administrator work requires `super-admin`. Tenant isolation, context, identity, token, tenant data, or tenant authorization (roles, permissions, grants, data scopes) work requires `multi-tenant`. Authentication, login, credential, MFA, session, hosted login, BFF, or identity-provider work requires `identity-auth`. Cross-domain work requires all affected active specialized blueprints.

Never silently modify a frozen blueprint. Architecture changes require a new version, hash-locked registry record, explicit status transition, and review evidence.

## Development rule: points, lines, surfaces and the power strip

Work is planned by the owner's rule `开发规则：点、线、面与插线板` (2026-12-07) in the sibling control plane's `../brix-enterprise/AGENTS.md`; read it there. In short:

- A point (a plugin or a feature) is finished before the next one starts: code, tests, end-to-end verification, docs and the merge, plus a deploy when one is needed. It connects to other points only through its published, locked contracts.
- The message standard link (commands, events, queries and endpoints) is the power strip, and plugins are the appliances plugged into it. Only the strip's socket specification is a one-way door: what plugins and callers build against and would have to change with it. For now that means the socket specification of the message standard link and of multi-tenancy.
- The strip's own safety is a two-way door. A gate on how a plugin is written inside waits for the plugin that needs it.

The queue and where each item went are in `../brix-enterprise/docs/v3.3.0-运行壳-标准链路收尾-设计方案.md` §11.1.
