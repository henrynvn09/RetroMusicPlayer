# Execute track and group repeats via an unrolled playback queue

When starting an Imported Album, its Track Entries and Track Groups are expanded into the flat `playingQueue` of `MusicService` (for example, `(Song 1 × 2, Song 2 × 1) × 3` enqueues 9 sequential items) rather than adding a stateful loop-counter engine inside `MusicService`. Unrolling preserves standard queue navigation (`Next`/`Previous` step one play instance at a time), accurate queue display, queue persistence across process restarts, notifications, Android Auto, and Cast without forking every playback consumer.
