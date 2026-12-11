# Hopi's log viewer, in debuggable variants only (docs/design/logs-viewer.md). The app's generated
# configuration names LogsEntry, the start sequence's logs tool, when the plugin put hopi-logs in
# the variant.
-keep class dev.koga.hopi.logs.internal.LogsEntry { <init>(...); *; }
