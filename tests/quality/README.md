# Lint-tool dependency notes

This package supplies the isolated ESLint container. Application dependencies remain in their respective frontend packages.
See [CI instructions](../../docs/CI.md) for the reusable verification workflow.

## TypeScript parser compatibility

The container uses TypeScript 6.0.3 because the selected TypeScript ESLint parser does not declare support for TypeScript 7.
Both applications continue to compile with TypeScript 7.0.2.
ESLint uses syntax-based recommended rules. It does not replace the application compiler.
Review this separation when the parser adds support for the application compiler version.

## Temporary minimatch override

The tooling package overrides `minimatch` to `11.0.1` for the reported `CVE-2026-118764` denial-of-service vulnerability.
See the [maintainer's advisory](https://github.com/isaacs/minimatch/security/advisories/GHSA-g3hv-75wg-m249).
The override affects this package only. It does not change application dependencies.

The major-version override passed a clean container installation, source linting, rejection fixtures, and security scans.
Remove it only after upstream tools accept a patched version and the quality and security checks pass.
Run the commands in the CI instructions after any dependency change.
