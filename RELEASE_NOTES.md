## MusicResync v1.10.0

This one is about getting the **right** lyrics, with **real** timing.

### No more "whole song at once" lyrics
One source sometimes answered with lyrics that had no timing at all, just every line stamped 0:00, and the app saved them as synced. Players then showed the full text and never scrolled. Every result is now checked for real timing before it counts as synced.

**Already have files like that?** They now show up as not synced. Run a batch download and they are searched again.

### Fewer wrong songs
- A song with the same name by someone else is no longer saved on its own. The artist has to match too.
- If the right song only has unsynced lyrics, you get those instead of a synced song by someone else with the same name.
- Remixes, live, sped up and slowed versions are told apart from the original. If only the original's lyrics exist, the app asks you instead of saving them.
- Searching a single song now warns you when the match may be a different song.
- Lyrics that run past the end of your song, or stop far too early, are no longer trusted.

### More places to find synced lyrics
- **YouTube Music** is a new source.
- **Apple Music** works again.
- **Spotify** is gone as a source, because the free service behind it shut down. Live lyrics for songs playing in Spotify still work.
- Sharing a song to the app now searches all your sources, not just the first result of one.

### Lyrics are saved in both places
Batch downloads now save an .lrc file next to the song **and** put the lyrics inside the music file, so more players show them. To change it, open the batch options: the .lrc switch is right there, and **Save in the song** is under Advanced.

### Other fixes
- With no internet, the app now asks you to connect to Wi-Fi or mobile data instead of showing an error or "no lyrics found".
- The **romanization** and **multi-person** settings had no effect on normal searches. Now they do. Multi-person starts switched off, because many players show its extra tags as text.
- If lyrics can't be saved, the app tells you why instead of saying "saved".
- The lyrics player pauses other music when it starts, stops for calls, and no longer crashes on files it can't play.
- Long lines stay on screen when they are highlighted in the player.
- Home: the tabs stay in reach while you scroll, titles get more room, some titles no longer show up blank, and rows grow with large text sizes.
- Going back after a search that found nothing no longer asks you to discard changes.

Install over your existing app. It's signed with the same key, so it upgrades in place and keeps your settings.
