# Xray and subscription interoperability — 2 November 2026

The reviewed core is **26.10.31**, commit `a4a3dff5b20c2faae567b742c172c7b95e75c083`.
It was the latest stable release returned by the official GitHub API on this date.
All three bundled executables come from the official release assets; both the GitHub asset digest and the accompanying `.dgst` SHA-256 matched before installation. Executable hashes and exact archive URLs are locked in `NATIVE_COMPONENTS.json`.

Upstream calls this an urgent security release and disables MPTCP by default because affected Linux kernels can expose a remote-root attack surface. Its announcement specifically includes Android SOCKS/HTTP LAN listeners. This update reduces that exposure; it does not update the operating system kernel. The earlier certificate-pinning advisory GHSA-5wf9-h793-w73c was already fixed upstream in 26.7.11.

Sources:

- [Official 26.10.31 release](https://github.com/XTLS/Xray-core/releases/tag/v26.10.31)
- [Official release metadata](https://api.github.com/repos/XTLS/Xray-core/releases/tags/v26.10.31)
- [Certificate-pinning advisory](https://github.com/XTLS/Xray-core/security/advisories/GHSA-5wf9-h793-w73c)

Run `python native/refresh-xray.py --check` for an offline binary check, or run the script without `--check` to restore exactly the reviewed assets. It does not select a newer release or change the lock. The ARMv7 asset retains the project's established upstream Linux ARMv7 executable because upstream does not publish a separate Android ARMv7 asset.

## JSON and XDrive

Modern 3x-ui JSON can contain flat `settings.address`, `port`, `id` and `encryption`; these fields are now parsed alongside the older `vnext/users` representation. Outbound-only and bare-outbound JSON retains complete transport settings and reachable proxy-chain dependencies. Imported listeners, global DNS and routing do not replace the app's configuration.

XDrive is a VLESS transport, not a separate share-link protocol. Its storage configuration must arrive through JSON. The import policy keeps its required Mux enabled even when optional global Mux is off, checks VLESS encryption/flow compatibility, and preserves Google Drive/S3/template parameters. Imported `local` storage is rejected because an untrusted subscription must not choose arbitrary local filesystem paths. TLS fragmentation is not injected into the cloud storage transport.

Sources:

- [3x-ui transport documentation](https://github.com/MHSanaei/3x-ui/blob/main/docs/content/docs/en/config/transports.mdx)
- [Core XDrive storage implementation](https://github.com/XTLS/Xray-core/blob/v26.10.31/transport/internet/xdrive/storage.go)

The official Windows 26.10.31 executable accepted a flat VLESS + XDrive Google Drive fixture with `run -test` (`Configuration OK`). This checks native configuration compatibility; it does not establish a working cloud account or measure a real XDrive connection. Android runtime and Gradle regression checks are coordinated separately by the root task.

## INCY and Happ

INCY publishes its crypt1 wire format and public key material in the MIT-licensed `@incy/link-encoder`. Splate decodes it locally with AES-256-GCM, validates the authenticated schema and HTTP(S) URL, bounds input size/name length, and retains the original crypt1 link for later copying/QR sharing. No online conversion service receives the subscription URL. The official cross-platform test vector is included in regression tests. Provider metadata remains preferred over an embedded name when the publisher supplies its own title.

This is interoperable URL obfuscation with a public shared key, not encryption intended to keep the URL secret from someone with the client. The packaged INCY license is in `app/src/main/assets/licenses/incy-link-encoder-LICENSE`.

Sources:

- [Official INCY deep-link specification](https://docs.incy.cc/en/deep-links/)
- [Published encoder at reviewed commit](https://github.com/INCY-DEV/incy-link-encoder/tree/455f00c34fa28d99b974bb30e9254b9f56fd7337)

Happ's official documentation describes its encrypted links but does not publish a stable decoder interoperability specification. Third-party decoders depend on extracted rotating vendor keys. These are not embedded here; unsupported encrypted Happ links receive a clear request for a normal HTTPS subscription. Plain Happ import links continue to work.

- [Official Happ import documentation](https://github.com/Flyfrog-LLC/Happ-docs/blob/main/faq/adding-configuration-subscription.md)
