# Changelog

All notable changes to Yoga Monitor are documented here.

## [0.7.0] - Unreleased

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
