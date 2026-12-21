# Security Policy

## Supported Versions

Security fixes are released for the latest `1.3.x` version only.

| Version | Supported |
| --- | --- |
| `1.3.x` | Yes |
| `< 1.3.0` | No |

## Reporting a Vulnerability

Please **do not** open a public GitHub issue for security vulnerabilities.

Instead, report it privately via [GitHub Security Advisories](https://github.com/splatedk-web/splatevpn-xray-client/security/advisories/new) or contact the maintainer via [Telegram](https://t.me/splatevpn) with:
- affected APK version and Android version;
- steps to reproduce or a proof of concept;
- potential impact.

Before sending logs or screenshots, remove private keys, UUIDs, passwords, and private subscription URLs.

## Verifying Downloads and Native Components

- Always download APKs from the official [GitHub Releases](https://github.com/splatedk-web/splatevpn-xray-client/releases) page.
- SplateVPN verifies the signing certificate, package name, and version before installing in-app updates.
- Pinned versions and SHA-256 digests for native cores (`libxray.so`, `libmihomo.so`, `libnaive.so`, `libamneziawg.so`, `libsplatetun.so`, `libtor.so`) and GeoData files are listed in [NATIVE_COMPONENTS.json](NATIVE_COMPONENTS.json).
- Gradle dependency checksums are pinned in `gradle/verification-metadata.xml` and verified in CI with `--dependency-verification strict`.
