# Changelog

All notable changes to InfraGlimpse are documented here.

## Unreleased

- Further changes are not yet released.

## [1.0.0] - 2026-11-28

### Added
- Stable InfraGlimpse branding, adaptive/round/themed launcher icons and a read-only About section.
- Configurable private Node Exporter job and instance selection for CPU, RAM, root-disk, network and Docker monitoring. Upgraded installations must save the pair in Settings before those panels can query data.
- Optional Pi-hole operational monitoring for enabled/disabled state, daily DNS queries and daily blocking percentage.
- Separate exporter scrape availability, source-timestamp freshness, stale-data handling and retained-previous-data indicators.
- Private job and instance selector configuration, validated and saved together in app-private settings.

### Known limitations
- Pi-hole exporter metrics do not verify successful DNS resolution, and scrape availability does not prove end-to-end service health.
- Monitoring is disabled until a valid selector pair is configured. There are no notifications or alerting, per-client DNS activity, or upstream details.
- Numerical readings remain subject to scrape timing, changing workloads and display rounding; exact network-rate precision and source-age alignment are not independently guaranteed.

## [0.8.0]

### Changed
- v0.8.0 branding work introduces the InfraGlimpse product name, connected-node launcher icon and read-only About section while retaining the existing Android application ID and monitoring behaviour.

## [0.7.0]

### Added
- Compact dashboard summaries for CPU, RAM, root filesystem and network measurements, with dedicated detail screens and historical charts.
- Selectable history durations and Docker inventory with container detail navigation.
- Responsive layouts, improved large-text handling, and clearer accessibility semantics for measurement summaries, refresh controls, history selection and saved-token removal.
- Expanded automated query, freshness, navigation, Docker presentation and Compose semantics regression coverage.

### Changed
- Refresh controls and lifecycle handling coordinate manual and automatic refresh while preserving per-panel status, freshness and retained data.

### Known limitations
- TalkBack speech behaviour and accessibility compliance have not been comprehensively validated. Chart speech, refresh-announcement coordination and Docker accessibility-focus restoration remain outstanding.
- Measurement timestamps describe source/evaluation data and are not exact spoken-word timing. Recognition and accessibility behavior require contextual review.
