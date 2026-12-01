# RetroMusic Curated Album Player

A local audio player centered on user-curated, repeatable playback programs built from device folders rather than an unfiltered device-wide media scan.

## Language

**Imported Album**:
A named, user-created playback program assembled from audio files in a selected folder, defining an ordered sequence of standalone tracks and groups with custom repeat counts.
_Avoid_: Custom album, folder playlist, practice list

**Media Album**:
The album title metadata embedded inside an audio file's tags, distinct from an Imported Album.
_Avoid_: Album (when referring solely to embedded file tags)

**Curated Library**:
The set of audio tracks and their artists that belong to at least one Imported Album; only items in the Curated Library appear across the app's tabs and search.
_Avoid_: Device library, global library

**Track Entry**:
An indexed placement of an audio track within an Imported Album (the same audio file may appear as multiple distinct Track Entries at different indices or inside different groups), each carrying its own repeat count (`0` or more, where `0` temporarily skips that entry).
_Avoid_: Raw file, playlist row, checkbox selection

**Track Group**:
A named, ordered sequence of Track Entries inside an Imported Album that repeats as a whole unit a specified number of times (`0` or more, where `0` temporarily skips the entire group) after each member entry completes its own repeats.
_Avoid_: Section, sub-album, loop folder, nested group

**Last Played**:
The timestamp when playback of an Imported Album was most recently started as an album program (unaffected by playing one of its tracks standalone from Songs or Artists).
_Avoid_: Last modified, track play time

**Album Manifest**:
The human-editable plain-text file (`<album-name>.txt`) stored inside an Imported Album's folder that serves as the synchronized text representation of its ordered Track Entries, Track Groups, and repeat counts.
_Avoid_: Playlist file, M3U, config file, export file
