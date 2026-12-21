<!--
SPDX-FileCopyrightText: 2026 Clark Communications Corporation
SPDX-License-Identifier: EPL-1.0
-->

# Changelog

Notable changes to [`com.dcj/inet.data`](https://clojars.org/com.dcj/inet.data), a fork of [llasram/inet.data](https://github.com/llasram/inet.data). The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [0.5.9] - 2026-12-20

First release of this fork. Upstream released `inet.data/inet.data` 0.5.7 in 2015 and then set `0.5.8-SNAPSHOT`, which it never released.

**The Clojure and Java source here is upstream 0.5.7 plus a copyright-year change.** Expect no behavioral difference from 0.5.7. The version number is 0.5.9 because that is the coordinate the private snapshot already used and that existing references name; everything below is packaging, not code.

### Changed

- Published to Clojars as `com.dcj/inet.data`. The fork existed only as `0.5.9-SNAPSHOT` in a private repository, reached with credentials from the environment, so no consumer could resolve it without them.
- Builds with `deps.edn` and `tools.build` rather than Leiningen and lein-ragel. `clojure -T:build ci` runs Ragel over `src/ragel`, compiles that and `src/java` with `javac --release 11`, and then checks the jar carries every class the Clojure imports.
- Depends on `com.dcj/hier-set` 1.2.1, which is now on Clojars. It was `1.2.1-SNAPSHOT` in the same private repository, so this library could not be resolved even by someone who had `inet.data` itself.
- Clojure 1.12.8, from 1.10.1.

### Added

- The JAR carries its Markdown API reference, this changelog, the license, and build provenance naming the commit it was built from.

`byteable` and `abracad` remain optional. `inet.data.s11n.byteable` and `inet.data.s11n.abracad` are the only namespaces that need them, and a consumer of `inet.data.ip` should not acquire Avro; they are declared in the `:test` and `:build` aliases rather than in `:deps`.

[0.5.9]: https://github.com/dcj/inet.data/releases/tag/v0.5.9
