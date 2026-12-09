# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](http://keepachangelog.com/)
and this project adheres to [Semantic Versioning](http://semver.org/).

## [Unreleased]

### Added
- `LinearAssetTypeConfig.trackingRequestPaginationEnabled` to page the tracking requests of linear assets with MediaTailor's `aws.nextToken`. Paged responses are merged into the known ad breaks. Disabled by default.
- `LinearAssetTypeConfig.trackingRetention` to bound the known ad breaks of a paged linear session: ad breaks that ended more than this duration before the newest known ad break are dropped. Should work for HLS and DASH, but it has only been tested on an HLS stream. Disabled by default.
- `MediaTailorLinearAd.adVerifications` exposing the `adVerifications` of a linear ad as `MediaTailorAdVerification`s, e.g. for an Open Measurement SDK integration
- `MediaTailorEvent.Warning`, emitted e.g. when tracking request pagination is enabled without a `trackingRetention`

### Changed
- The constructors of `LinearAssetTypeConfig` and the constructor and `copy` of `MediaTailorLinearAd` have new parameters. This is source-compatible, but not binary-compatible: code compiled against 0.1.3 must be recompiled
- `MediaTailorEvent` has the new subclass `Warning`. This is not source-compatible for an exhaustive `when` over `MediaTailorEvent` without an `else` branch: it needs a branch for `Warning`

## [0.1.3] - 2025-12-17

### Fixed
- `IndexOutOfBoundsException` when MediaTailorAdBreak (Avail) contains no ads. When player reaches such ad break `AdBreakStarted` and `AdBreakFinished` are emitted, but no `AdStarted` or `AdFinished` are emitted

## [0.1.2] - 2025-09-03

### Fixed

- Race condition that could cause `IndexOutOfBoundsException` when `MediaTailorAdBreak`s got removed during playback

## [0.1.1] - 2025-07-11

### Fixed

- `IndexOutOfBoundsException` when jumping from an ad break to another ad break with less ads then the previous active ad index
- `MediaTailorSessionManager` not emitting all ad related events when seeking or time shifting from an active ad break to another ad break

## [0.1.0-alpha.6] - 2025-07-03

### Added

- Initial alpha release of the MediaTailor integration for Bitmovin Player Android
