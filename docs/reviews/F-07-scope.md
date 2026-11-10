# F-07-scope — Retain inactivity timers and defer session management

**Status:** Approved

**Historical task record:** Results apply to the recorded verification dates and revisions. Later approved tasks can supersede implementation details. Use authoritative documents for current requirements.
**Date:** 2026-11-06
**Approval:** Developer approved this documentation update in chat on 6 November 2026.

## Summary

The developer approved retaining the staff inactivity timer and deferring session viewing and individual revocation indefinitely.
This documentation update records the scope split. It does not implement the timer.

## Changes Made

- [PRD Sections 15.8 and 22.1](../PRD_v1.2.md): retain the timer and existing revocation controls. Defer session management without a phase or date.
- [TDD Section 6.2](../TDD_v0.17.md): align the technical scope and preserve future requirements.
- [Phase 1 plan](../IMPLEMENTATION_PLAN_Phase1.md): narrow F-07 and exclude deferred functions from deployment and acceptance gates.

## Automated Verification

6 November 2026: `git diff --check` passed. A one-time Python check passed all 26 assertions for the branch base, scope consistency, completion gates, and relative file links. No application tests ran because only documentation changed.

## Manual Verification

Compare the referenced sections. Confirm that the timer remains required and that deferred functions do not block Phase 1 acceptance.

## Issues / Review Notes

At this review on 6 November 2026, timer implementation was incomplete. Qualifying foreground actions still required an approved feature contract.
The implementation then expired staff sessions 30 minutes after login, including during active use.
The later [F-07 report](F-07.md) records the completed timer implementation and its verification.
