# Scope library tabs to Imported Albums only

Instead of populating Artists, Songs, and Search from a global Android `MediaStore` scan of the device, the app restricts its visible library exclusively to tracks belonging to at least one Imported Album. Because this fork turns the player into a deliberate folder-import workflow, showing unimported device audio (ringtones, voice notes, unrelated downloads) in Artists and Songs would contradict the curated mental model on Tab 1.

## Consequences

- Deleting the last Imported Album that references a track removes that track (and potentially its artist) from the Artists, Songs, and Search views without deleting the underlying audio file on disk.
