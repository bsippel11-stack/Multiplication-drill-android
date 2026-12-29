# Audiobooks

A personal audiobook player (package `com.bsippel.audiobooks`, a separate app from the invoice app).
It downloads new audiobooks from the seedbox over SFTP, keeps a library grouped by series, and plays
them with your place saved.

## What it does

- **Downloads by itself.** Every 15 minutes (Settings: 15 min … 12 h, or only when you tap Sync) it looks
  in the server's download folder (`downloads/rtorrent` by default), and downloads books it doesn't have yet,
  picking up where it stopped if a download is cut off. Files changed in the last 10 minutes are still
  downloading on the server and wait for the next check. Wi-Fi only by default.
- **What counts as a book:** an audio file in the folder; a folder of audio (mp3 parts in order, "CD 1"/"Disc 2"
  folders included); each .m4b in a folder holding several (an author's or series' pack); book folders inside a
  series folder. rtorrent's `.meta` files and non-audio files are skipped.
- **Details and cover:** the file's own tags, cover and chapters first; then Claude with a web search (your API key,
  Settings) for title, author, narrator, series and number, published date, publisher and the publisher's summary,
  and a cover; Google Books (free) fills gaps. Default model Claude Opus 5.6 (about 10–20¢ a book; Sonnet and
  Haiku are cheaper choices in Settings). Opus 5.6 needs the API account's standard 30-day data retention.
- **Chapters:** .m4b QuickTime chapter tracks and Nero `chpl` lists, mp3 ID3 `CHAP` frames; a book of several
  files without chapters gets one chapter per file.
- **Library:** series in book order, then the other books; a "Continue" bar for the book you're on.
- **Book screen:** cover, title, author, narrator, series, published, publisher, summary; **Listen** and
  **Delete** (deletes on the server, and its `.meta` file, and on the phone; if the server can't be reached,
  "Delete from phone only" also stops it being downloaded again).
- **Player:** cover, chapter, author, chapter progress with time gone / left, previous chapter, back 15 s,
  play/pause, ahead 15 s, next chapter, speed, sleep timer, chapter list. Lock screen and headphone controls.
  Your place is saved every 5 seconds and on pause; Play resumes there (a new or finished book starts at the beginning).
- **Sleep timer:** tap the moon to start (tap again to stop). Press and hold for the length and the automatic
  hours (e.g. 9 PM–6 AM: it starts by itself when you press play then). The last 30 seconds fade out; when it ends
  playback stops and backs up 30 s, over the part that faded. Flip the phone over (screen up ↔ down) to start it
  again at full volume.
- **Widget** (4 x 1): cover, title, author, back 15 / play-pause / ahead 15. Any tap opens the app and does what was tapped.
- **Setup screen** (first start, and Settings › Setup & permissions): notifications, no battery limits (so it plays
  and downloads with the screen off and power saving doesn't close it), optional file access (books in a visible
  `Audiobooks` folder), Samsung's Never sleeping apps, and the server login.
- **Problem reports** (repo rule): crashes and every error have Copy details; Settings › Problem reports.

The server login and the Claude key are typed in on the phone (Settings) and stored only there.
The server's SSH key is remembered on the first connection; if it ever changes, the password isn't sent.

## Build

```sh
./gradlew testDebugUnitTest assembleDebug
```

Tests: scan rules on the seedbox's layout, name guessing, chapters from built .m4b/.mp3 files, sleep timer/flip/hours,
a real SFTP server (Apache MINA) for listing, resumed downloads and deletes, a fake Claude that answers with web-search
blocks, and turning the phone on each screen.

## Versions

- **1.0** (1): first version.
- **1.1** (2): a refused login no longer retries the same password until the server hangs up ("Too many authentication
  failures"); it tries once and says the username or password was refused. Pasted passwords lose stray spaces;
  Settings has Show password.
- **1.2** (3): the player screen showed only its top row (a spacer stretched to the screen's height and pushed the rest
  off); every screen now stays clear of the status bar and the navigation buttons; the player shows the book before
  playback is ready. Layout test at the Galaxy S24 Ultra's size.
- **1.3** (4): every screen stays in portrait; the widget is exactly 4 x 1 (cover, title, author, back 15 · play · ahead 15 in one row).

- **1.4** (5): the player spreads out to fill the screen (bigger cover, even spacing); smaller one-line chapter list with lengths on the right.
- **1.5** (6): follows the phone's dark/light mode. Highlights are venom green in dark mode and deep forest green in light mode, including the chosen item in dropdowns (it was nearly invisible before).
- **1.6** (7): each series in the library starts folded into one card; tap it to open or fold its books.
- **1.7** (8): series with similar names by the same author share one shelf ("The War Game" and "The War Game: A LitRPG
  Space Adventure"), while different series stay apart ("The Hero Game").
- **1.8** (9): long-press a book (or use the button on its page) to **Correct series**: pick one of your series, type a
  new name, or take it out of any series. Your choice sticks when details are looked up again.
- **1.9** (10): the widget's new look: the cover fills its left side edge to edge; author, title and a headphones mark
  on the right with back 15 · play · ahead 15 underneath.
- **1.10** (11): press and hold **⟳ Sync** to choose how often the server is checked for new books.
- **2.0** (12):
  - **rTorrent:** the app talks to rTorrent through the SSH login (its control socket, found in rtorrent.rc, or a
    python3 relay on the server). Books download to the phone as soon as rTorrent finishes them; ones still
    downloading on the seedbox show in the library with their percentage, and the app checks again every few minutes
    until they're done.
  - **Add downloads:** the **+** button takes a magnet link (one on the clipboard is filled in) or a .torrent file;
    magnet links and .torrent files opened or shared from other apps work too. .torrent files go in rTorrent's watch folder.
  - **Clean-up** (Settings, on by default): once a book is on the phone, its torrent comes out of rTorrent and its files
    are deleted on the server. Delete also takes the torrent out.
  - **Faster downloads:** big files come down in 4 pieces at once over separate connections (Settings: 1–8), and pick up
    where they stopped.
  - **Profiles:** a profile name gives a phone its own folder (downloads/rtorrent/<name>), for sharing one seedbox.
  - **Invites:** Settings › Make an invite saves the seedbox login in a file locked with a passphrase (AES-256-GCM,
    PBKDF2), never with the Claude key. A friend's app joins from a link to it (a Synology share link works) or the
    file, the passphrase and their name.
- **2.1** (13): lock screen and notification controls are back 15 s · play/pause · ahead 15 s.
- **2.2** (14): rTorrent through its RPC web address (Ultra.cc: https://you.server.usbx.me/RPC2, filled in by itself) with the ruTorrent login; a refused login says so in the library status line.
- **2.3** (15): profiles mark their folder on the server; with a profile, "Also show books in the main folder" shows
  books from before profiles but never another profile's folder.
- **2.4** (16): invites are file-only: Make an invite saves the locked file; Join with an invite opens it.
- **2.5** (17): a phone set up from an invite never shows the login: Settings says "Set up from an invite" (name and
  Remove this setup only), no Make an invite, and status lines and problem reports blank out the address, usernames
  and passwords. App data isn't included in phone backups.
- **2.6** (18): the lock screen 15-second buttons are the app's own custom buttons (2.1's seek buttons didn't show on Samsung).
- **2.7** (19): Android Auto. The player service is a media library (Continue / Series / All books, grids of covers
  with progress), plays a tapped book from your saved place, "play <title>" by voice, resumes the last book, and the
  15-second buttons show in the car. Covers reach Auto through a read-only `CoverProvider`. Sideloaded: turn on
  Unknown sources in Android Auto's developer settings.
- **2.8** (20): "Correct title & series" edits the title too; a typed title is kept through lookups, and corrections made while a book is on the seedbox carry over when it downloads.
- **2.9** (21): Settings › Android Auto: a log of which apps asked the player for its library, and Copy Android Auto check (with Android Auto's version) to find why the car doesn't list the app.
- **2.10** (22): app icon book in venom green (#9CF01C) instead of yellow.
- **3.0** (23): listeners. Each listener (inside a profile) has their own place, finished marks, speed and current book;
  "🎧 Name ▾" on the library switches. Places sync across devices through the seedbox
  (`<profile folder>/.audiobooks-listeners/<name>.json`, newest per book wins; the book loaded here asks "Jump there?").
  `family.json` holds the listeners, kids, parent PIN (hashed) and the kids' shelf. Kid listeners see only the kids'
  shelf, no Settings / + / Delete / edits; the PIN guards switching back and Settings (press and hold the name).
  Settings › Listeners: add/remove, Kid switch, lock this device to a listener, device name, parent PIN, sync now.
  New devices take the family's first listener. The player's ⌄ is gone.
- **3.0.1** (24): Settings › Listeners: the ✕ button no longer squeezes listener names to nothing (layout test at Brett's phone size).
- **3.0.2** (25): fix summaries not filling in. Saving a Claude key now re-looks-up every book missing a summary
  (before: only books with a blank series, so books that got a series from the filename were skipped). New Settings
  button "Look up missing details now" with a count, using Claude if a key is set, else Google Books.
- **3.1** (26): out-of-credit (and timeouts / no internet) no longer latch a book as looked-up, so lookups retry on
  the next sync once credit is added. New Settings switch "Use Google Books only (skip Claude)" for testing without
  spending API credit; the key stays saved. ("credit balance too low" was why no summaries pulled: the API account
  was out of credit, not an app bug.)
- **3.2** (27): invites now carry "Also show books in the main folder", so a new device set up from an invite sees the
  same library (fixes a new device scanning only the profile subfolder). Book page kid control relabelled "Mark as a
  kids' book" / "Remove from kids' books" with a clear "A kids' book" / "Not a kids' book" status.
- **3.3** (28): the app finds the fastest number of download connections itself — it benchmarks a few counts
  (1,2,4,8,12,16) against the biggest book on the seedbox and keeps the fewest that reaches the top speed, run
  automatically before the first big download and on demand via Settings › "Test my download speed now". No more
  manual connection-count picker. Progress sync no longer opens a second connection while a download is already
  connected (it piggybacks and flushes when the sync finishes).
- **3.4** (29): fixed the Series dropdown in "Correct title & series" (and every other dropdown) showing blank after you
  pick a choice on Samsung One UI — the closed box now uses a plain text row, the drop-down list keeps the checked row.
- **3.5** (30): the speed test now finds a file to measure even when your books are in the main folder (it falls back
  from your profile folder to the whole downloads folder), and when it can't find one it shows exactly which folders it
  looked in and how many audio files it saw, with Copy details.
- **3.6** (31): seedbox clean-up is now OFF by default and never flips silently. It deleted a book's files from the
  seedbox (and stopped seeding) once the book was on the phone — which also left new devices with nothing to download.
  Renamed to "Delete each book from the seedbox after it downloads" with a confirm dialog before you can turn it on.
- **3.7** (32): in-app updates. The app checks the project's public GitHub releases once a day (and via Settings ›
  "Check for updates"); when a newer version is published it offers a one-tap Download & install. Because every build
  shares the committed signing key, the update installs over the top and keeps all data — no reinstall. Each release
  carries one APK asset named Audiobooks-<versionCode>.apk, which the app uses to spot a newer build.
- **3.8** (33): shared library across devices on the same profile. The book page now offers "Remove from this phone
  only" (keeps the seedbox copy and other devices) and "Delete everywhere" (removes it from the phone and seedbox and
  writes a tombstone to a shared manifest, so other devices delete their copy on next sync; a re-added book clears its
  tombstone). "Check for updates" moved to a button on the Settings title row.
- **3.9** (34): fixed the Settings password field showing in plain text — `isSingleLine` was clearing the password
  mask, so `inputType` is now applied last. Masked by default; "Show password" still reveals it.
- **3.10** (35): fixed skip/chapter-change restarting a book from the beginning when its duration never parsed (showed
  "0 s", e.g. an m4b whose length wasn't read). The player now backfills the true duration on load (STATE_READY /
  item transition) and `skip` works on the player's own timeline; `seekGlobal` falls back to the player's length so a
  target is never clamped to 0. Also enabled MP3 constant-bitrate seeking for VBR MP3s with no seek index.
- **3.11** (36): books with a blank cover in the app (e.g. an m4b whose art the tag scanner missed) now pick up the
  cover embedded in the file — the player saves `mediaMetadata.artworkData` (the same art the lock screen /
  notification / Android Auto show) as the book's cover when it has none. Cover resolution order is embedded →
  cover.jpg beside the file → Claude/Google lookup; the player closes the m4b-embedded gap the scanner left.
