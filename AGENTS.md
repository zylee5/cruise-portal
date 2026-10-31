# AGENTS.md — Cruise Portal

## Project Overview

Cruise Portal provides passenger services and selected crew operations for one ship across multiple voyages. Follow the scope and data restrictions of the active implementation phase. The approved TDD defines the technology stack and architecture.

## Sources of Truth

- `PRD_v*.md`: Product behavior, business rules, phase scope, and open product decisions.
- `TDD_v*.md`: Approved technical design, architecture, and implementation constraints.
- `IMPLEMENTATION_PLAN_Phase*.md`: Tasks, execution order, acceptance checks, and approvals for the active phase.
- Approved feature contracts: Final feature-specific implementation details.

Identify the current **approved** document versions and **active phase** from document status and developer instructions; do not assume the highest version or phase number is authoritative. Ask if the applicable source is unclear. Read relevant sections as needed rather than duplicating them here.

## Essential Guardrails

- Do not invent missing business rules or treat examples or unfinished contracts as approved decisions.
- Before implementing a task, check whether an approved feature contract is required. If required and missing or unapproved, draft or update it using the relevant PRD, TDD, implementation plan, and existing codebase. Identify unresolved product or technical decisions without inventing solutions. Present the contract for developer review and obtain explicit approval before implementing the dependent task. Continue independent authorized work when possible.
- Follow the TDD's architecture, security, and data-consistency constraints, and the active plan's scope and verification requirements. Do not implement future-phase work without authorization.
- Follow the active implementation plan one task at a time. Respect its developer-approval gates before committing, merging, marking a task complete, or starting the next task.

## UI/UX Design — Impeccable

Proactively use the globally installed Impeccable skill for tasks involving meaningful frontend UI/UX work.

- Read `PRODUCT.md` and `DESIGN.md` when available.
- Use `shape` before implementing substantial new screens or interaction workflows.
- Follow approved design decisions in `DESIGN.md`.
- Use `critique`, `audit`, `harden`, and `polish` when relevant to improve implemented interfaces.
- Document approved reusable design decisions in `DESIGN.md`.
- Skip Impeccable for backend-only, infrastructure, database, and other non-UI tasks.
- Keep design work within the active task scope and existing developer approval process.

## Credentials and Secrets

For development, deployment, or environment configuration, ask me to provide or explicitly authorize the generation of required credentials and secrets. Never independently invent, generate, or choose credential values.

You may prepare configuration templates (such as `.env.example`) with placeholders, but must ask me before populating actual credential values.

This restriction does not apply to fictional credentials used exclusively in isolated, disposable automated tests.

Store secrets securely. Never hardcode, commit, log, or expose them.
