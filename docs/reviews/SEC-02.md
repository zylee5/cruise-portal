# SEC-02 — Separate host and menu storage permissions

**Status** — Approved

## Summary

Codex assigned menu storage to a dedicated role. The backend receives a temporary session. Only the host can use the instance profile after rollout.

## Changes made

Terraform restricts instance metadata and grants the menu role access to the menu bucket. The host renews the session every ten minutes. Compose mounts the session directory read-only in the backend.

## Automated verification

On 27 November 2026, full local verification and both security scripts passed. The [deployment tests](../../tests/local/server-deploy.test.sh) checked permissions, renewal, and preservation of the previous session on failure. The [SDK test](../../backend/src/test/java/com/cruiseportal/dining/MenuIdentityRotationTests.java) confirmed that a running provider read the new session after expiration. Its initial offline run lacked the JUnit provider. The repeat run passed. Terraform validation passed outside the local sandbox.

## Manual verification

Create the role first. Deploy the backend profile and run the [storage check](../../backend/src/test/java/com/cruiseportal/dining/MenuStorageDeploymentCheck.java). Then restrict host metadata and verify storage, IAM permissions, deployment, and backup.

## Issues / review notes

The first quality run flagged a literal in the AWS query. The script documents the required quoting and the full quality check passed on its second run. Cloud verification follows deployment.
