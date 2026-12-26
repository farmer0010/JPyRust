# Security Policy

## Supported versions

Only the latest minor release (4.1.x today) receives security fixes, as a patch release. Older versions get none; upgrade to the latest release.

## Reporting a vulnerability

Please do not open a public issue for security problems.

Report privately through GitHub: open the repository's **Security** tab and choose **Report a vulnerability**, or go straight to <https://github.com/farmer0010/JPyRust/security/advisories/new>.

Please include the affected version, platform (OS and architecture), and steps to reproduce.

## What happens next

JPyRust has one maintainer, so these are targets, not guarantees:

| Step | Target |
| --- | --- |
| Reply that the report was received | within 7 days |
| Confirm or decline the issue, with an assessment of its severity | within 14 days |
| Patch release for a confirmed high or critical issue | within 30 days of confirmation |
| Patch release for a confirmed low or moderate issue | with the next release, at most 90 days |

The fix is published together with a GitHub security advisory (and a CVE where it qualifies), which credits the reporter unless they ask not to be named. Please keep the details private until then, or for 90 days after the report, whichever comes first.

## Software bill of materials

Every GitHub release after 3.5.1 carries two CycloneDX SBOMs: `jpyrust-<version>-java.cdx.json` for the Java API (it has no runtime dependencies) and `jpyrust-<version>-native.cdx.json` for the Rust crates compiled into the bundled native libraries. The Python packages a worker installs are pinned in [`requirements.txt`](../requirements.txt) and [`python-core/extras/`](../python-core/extras), checked weekly against OSV.

Releases after 4.0.0 also carry a signed SLSA build provenance, `jpyrust-<version>.intoto.jsonl`, for every file of the GitHub release: it records that the tag's build workflow in this repository produced them. Check a downloaded file with the GitHub CLI:

```bash
gh attestation verify jpyrust-4.1.1.jar -R farmer0010/JPyRust
```

The JAR on Maven Central is built by the same job but is not one of the attested files; it is signed with the project's PGP key, as Central requires.

## Areas of particular interest

- Shared memory between the JVM and the Python daemon (access control, especially on Windows)
- Native library extraction and loading (`NativeLoader`)
- Python module loading (every `.py` file in each `moduleDir(...)` is imported at daemon start)
- The Python environment provisioned under `~/.jpyrust/<instanceId>/`
