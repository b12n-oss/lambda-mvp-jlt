# Changelog

All notable changes to this project are documented here.

## [Unreleased]

### Changed

- Default jolt is v0.8.33 (was v0.8.27), and `jolt image` builds with `joltc build --closed-world --opt` (`JOLT_BUILD_FLAGS`; `""` gives the plain build). Measured on Lambda, 2026-12-06: Max Memory Used 128 MB -> 95 MB, `bootstrap` 20.1 MB -> 13.6 MB, every cold sample under 401 ms against four of six above 470 ms before. v0.8.33 no longer takes Chez from `PATH`, so the Dockerfile sets `JOLT_CHEZ`. See `docs/guide/cold-warm-boot.md`.
- Tasks moved from `bb.edn` into `deps.edn`, and every script runs on jolt, so babashka is no longer needed. `jolt <task>` works as `bb <task>` did.
- `jolt bench` runs every tier `BENCH_RUNS` times (default 3, interleaved) and prints medians and ranges, prints the build it measured from the new `dist/build-info.edn`, and forces each cold start with a fresh `BENCH_NONCE` variable merged into the function's environment. The warm median is now a true median for an even sample count.
- Default jolt is v0.8.27 (was v0.8.9). The Dockerfile now clones jolt before Chez and applies jolt's own Chez kernel patches (`CHEZ_PATCHES=1`, the default; `0` builds stock Chez), installing `patch` and `diffutils` for its patch script. Measured on 2026-11-14: Max Memory Used 178 MB -> 128 MB, Cold Init unchanged within noise. See `docs/guide/cold-warm-boot.md`.

### Added

- The Web Adapter variant: `LAMBDA_VARIANT=web jolt image` serves the same handler with [plumeria](https://github.com/jlt-commons/plumeria) behind AWS's Lambda Web Adapter layer, deployed as `lambda-mvp-jlt-web`. `jolt probe:web` checks it offline. Benched against the runtime variant on 2026-12-06 it cold-starts 100-230 ms slower and holds about 28 MB more. See `docs/guide/web-adapter.md`.
- Initial public release preparation.
- x86_64 builds: `LAMBDA_ARCH=x86_64 jolt image` (default stays `arm64`); `jolt deploy` reads the architecture from `dist/bootstrap`'s ELF header and passes it on both create and update. Thanks to [@codegod100](https://github.com/codegod100) for this contribution ([#2](https://github.com/b12n-oss/lambda-mvp-jlt/pull/2)), verified end to end on x86_64 Linux and, separately, against the project's own arm64 default on Apple Silicon.
- `jolt demo`: `image` + `deploy` + `invoke` in one command, with every prerequisite (tools, AWS credentials and region, Docker access, emulation for `LAMBDA_ARCH`) checked before the build starts. Also from [#2](https://github.com/b12n-oss/lambda-mvp-jlt/pull/2).
- LocalStack support: `jolt localstack:demo` runs deploy + invoke against a local LocalStack container, with no AWS account, credentials, or cost. One switch, `LAMBDA_ENDPOINT_URL`, redirects every aws CLI call this repo makes to the emulator (dummy credentials included); unset, everything behaves exactly as before. See `docs/guide/localstack.md`.

## [0.1.0]

- Extracted the custom-runtime core (Runtime API loop, demo handler, offline probe) from the private `b12n-lambda-jolt` project, generalized: no hardcoded AWS profile, account, or region anywhere.
- AL2023 Docker build (`jolt image`): Chez Scheme and jolt from source, `arm64`-pinned, with `JOLT_VERSION`/`CHEZ_VERSION` as overridable build args.
- Generic, idempotent AWS lifecycle tool (`jolt deploy`/`jolt invoke`/`jolt teardown`), driven entirely by the caller's own `aws` CLI configuration.
- `jolt bench`: measures and compares cold-vs-warm Lambda boot time across memory tiers, with a `FunctionError`-aware invoke path so a crashing function never silently reports bogus timing data.
- Live-verified against a real AWS account during development, which caught three bugs no offline test could have: a deploy memory default below jolt's own heap ceiling, `jolt bench` default tiers that hit the same ceiling and then a real AWS account quota limit, and the `FunctionError` detection gap above.
