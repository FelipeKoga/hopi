# Hopi's analytics debugger, in debuggable variants only (docs/design/analytics-debugger.md).
# The app's generated configuration names AnalyticsEntry, the start sequence's analytics tool, when
# the plugin put hopi-analytics in the variant.
-keep class dev.koga.hopi.analytics.internal.AnalyticsEntry { <init>(...); *; }
