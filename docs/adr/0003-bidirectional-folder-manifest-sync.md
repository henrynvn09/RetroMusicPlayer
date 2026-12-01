# Synchronize Imported Albums with `<album-name>.txt` manifests in their source folder

Each Imported Album is backed by a human-editable plain-text manifest (`<album-name>.txt`) inside its chosen SAF folder using a lightweight bracketed repeat syntax (`Song,N` and `[Group Name ... ],N`), kept bi-directionally synchronized with a local Room projection. Standard playlist formats like M3U cannot express nested group and per-entry repeat counts cleanly, while Room-only storage would prevent hand-editing and folder portability across devices.

## Consequences

- Each Imported Album is scoped to a single root folder (with optional relative `subfolder/` track paths) so the folder plus `<album-name>.txt` remains self-contained and portable.
- Playback state such as `Last Played` stays in Room rather than inside `<album-name>.txt` so starting playback does not mutate the manifest file on disk.
- If an external edit introduces a syntax error in `<album-name>.txt`, the app surfaces the line error and refuses to overwrite the file from the UI until resolved.
