## MusicResync v1.9.0

### Lyrics inside the song, no extra .lrc files (#23)
New in Settings: **Save lyrics as** lets you pick where lyrics go.
- **.lrc file**: a separate file next to each song, like before. This stays the default.
- **In the song**: written into the song file itself, so no extra .lrc files pile up in your folders.
- **Both**: inside the song and as a .lrc file.

The timing screen's Apply, plain-lyrics saves and batch runs all follow it. The batch options switches change along with it.

### Back no longer saves lyrics you didn't want (#23)
Leaving "Adjust timing & preview" with Back used to write a .lrc file even if you never pressed Apply. Now Back just takes you back to the search result, where you can still save, embed or discard. Only **Apply** saves. The result is shown again right away instead of being searched for a second time.

For a song you open from Home, Back now asks before throwing away a timing change you haven't applied.

### Know when a new version is out
When a new version is released, the app tells you once or twice with a short "what's new" note, and then keeps a small **Update** button in the top right of the home screen. It opens the release page on GitHub. Nothing is downloaded or installed without you.

### Smaller fixes
- **Remove current lyrics** also removes lyrics stored inside the song, not just the .lrc file. Before, they came straight back.
- **Thumbnail picker**: tap a cover to select it, then press **Use this cover**. A mis-tap no longer replaces the song's art right away. Covers fade in while loading, and links that don't load are left out instead of showing empty squares.
- The timing screen's Apply button can't be pressed twice while it's saving, and a failed save now says so instead of leaving quietly.

Install over your existing app. It's signed with the same key, so it upgrades in place and keeps your settings.
