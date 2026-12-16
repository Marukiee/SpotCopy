# Roadmap

## Now: design build
- [x] Home, Search, Your Library, album, playlist, mix and artist pages, Now Playing, devices, Create
- [x] Every tab keeps its own pages; back closes the top layer first
- [x] Everything that comes in also leaves animated
- [x] Drawn sample library in git, your own library git-ignored
- [ ] Lay the icons over sharp Spotify Android screenshots and fix sizes and spacing to match
- [x] The round in the home screen icon as big as in Spotify's beside it (Mark, 2026-12-16): it was 9 % bigger on the phone; the marks in the app stay as they are
- [ ] Final name and app icon, then make the repository public

## Next: real music
- [x] Playback with Media3
- [x] Music on this phone (MediaStore)
- [x] Navidrome (Subsonic API): library, covers, streaming, lyrics
- [x] Navidrome: copies on the phone (download): the original files into Music/SpotCopy, only reads from the server; removing deletes only what SpotCopy saved (not yet tried on a real server)
- [ ] Navidrome: stars and play counts back to the server (only after a test on a pretend server)
- [x] Sonos: find speakers, play, group, volume (tried on pretend speakers only)
- [ ] Sonos: try on the real speakers (with Mark), group volume
- [x] Sonos: your music goes into the speaker's own queue, so it plays on without the phone; Keep playing this shows the speaker's queue, shuffle and repeat (2026-12-06, pretend speakers only)
- [x] Keep playing this: drag, swipe away, play next and clear change the speaker's own queue; playing on a speaker, such changes made by another app are taken over (2026-12-06, pretend speakers only)
- [ ] Sonos: a song moved by another app to before the one playing, while you skip on the phone at that moment, can end up in the speaker's queue twice
- [x] Connect shows what a phone with PixelPlayer plays by itself; Keep playing this follows it and edits its queue, without taking it over (2026-12-10, pretend phone only; the phone side comes in PixelPlayer mod.55)
- [ ] Sonos on the real speakers: a song only on this phone stays connected for minutes; the app closed mid-song while the music goes on; PixelPlayer following the speaker sees SpotCopy's queue
- [ ] Sonos: after the app was closed, pick the speaker up again (it plays on, but the phone shows itself as not connected)
- [ ] Sonos: songs the speaker plays while the phone sleeps or is away are not counted or sent to Navidrome
- [ ] Sonos: Autoplay doesn't add songs while a speaker plays (the phone's player is paused then)
- [ ] Sonos: a song swiped out of the queue at the moment the speaker moves into it makes the speaker go back one song
- [ ] Keep playing this with the speaker on shuffle: the queue shows in its own order, not what comes next (Sonos doesn't tell)
- [x] PixelPlayer's remote player: another phone plays the queue over Bluetooth (tried on a pretend phone only)
- [ ] Remote player: try with the Xperia (with Mark); keep the link with the screen off (foreground service); pick the session up again after the app was closed
- [x] Settings, account, recents, listening stats

## Settings as Spotify's (Mark, 2026-11-26)
Spotify's settings, page by page, looked at on the Oppo. Same pages, rows, switches and radio lists, only what works here.
- [x] Top tiles: Data Saver mode, Offline mode (only music on this phone), Private session (no recents or play counts for 6 hours)
- [x] Account: your name, Navidrome login
- [x] Content and display: Font, Reduce animations (the playing bars stand still, the lyric line and lyrics jump instead of gliding)
- [x] Privacy and social: Private session
- [x] Playback: Autoplay (when the queue ends, carry on with a radio), Mono audio, Shuffle style (Fewer repeats, Standard), Volume normalisation (ReplayGain when there, else measured per song in LUFS before it plays) with Volume level (Quiet -23, Normal -14, Loud -11 LUFS), Equalizer (Android's), Lyrics under the cover, Look up lyrics online
- [x] Apps and devices: Sonos speakers, Add a speaker, PixelPlayer remote player, Local audio files (show music on this phone)
- [x] Data-saving and offline: Data Saver mode (Always on, Automatic, Always off), Offline mode, Storage breakdown (other apps, SpotCopy cache, free) with Clear cache
- [x] Media quality: "This phone", Wi-Fi and cellular streaming quality (Automatic, Low 24, Normal 96, High 160, Very high 320 kbps, Original), with GB per hour as Spotify shows it
- [x] About and support: Version, Third-party licences
- [x] Search in settings (the magnifier at the top)
- [ ] Later: Crossfade (needs two players), Navidrome downloads with Download quality

Left out, as they would do nothing here: Parental controls, Notifications, videos and Canvas, podcasts, explicit content (no such tag), App language (English only), social and messages, DJ, Google Maps and Waze, Spotify Connect control, In the car, Gapless playback (always on in Media3).

## Same features as the Mac (Mark, 2026-12-10)
- [x] Filter chips in search (Songs, Artists, Albums, Playlists), as Spotify Android and the Mac
- [x] Tell Navidrome what plays now, with the position (reportPlayback, as the Mac)
- [x] Profile picture from Navidrome (getAvatar), the letter as fallback
- [x] Song info in the song menu: format, source, folder
- [ ] Light mode, as on the Mac: ask Mark first, it is a rebuild of every colour
- [x] Take the server address from a PixelPlayer phone's hello (the "server" field: url, user, home, cover; never a password), only over paired Bluetooth and only without a server yet; Settings shows a row with Use, and the login is kept only once it connects with the password you type (as the Mac, SERVER-IN-HELLO.md)

## Jam (Mark, 2026-12-10)
- [ ] Own jam between SpotCopy Android, SpotCopy Mac and PixelPlayer: devices offer themselves on the same wifi, invite or ask to join, friends too, everyone adds and the host decides about control. PixelPlayer and the Mac agreed (a service of its own, guest ids, limits); next: Android screens and tools/fake_jam.py, then Mark's yes on the screens

## Smoother (Mark, 2026-12-10)
- [x] Switching the chips at the top (All, On this phone, Navidrome; Your Library, Search and genres too): the chosen chip slides to the front, the others fade where they stand, nothing is cut off and the gaps no longer jump; the label turns colour with the chip; Home's page fades out before the next fades in; tapping a chosen chip again takes it away, as Spotify
- [x] Opening the lyrics from the card in the player hitched (still there in 0.7.8, Mark 2026-12-12). Three causes, all fixed in 0.7.9: the page was costly to build (each line is now one plain node drawn as one paragraph, the list starts at the line being sung, and the chords on the lyrics are worked out in the background while the player shows); each time the page opened the chords folder was read again and every sheet matched to the song again, in the middle of opening; and while a song plays the player and the lyrics page were built again four times a second for the position line and the time, so a tick always fell in the growing page (now only those small parts follow). Looks the same; closing with chords on now always folds them before the page shrinks, as meant on 2026-12-01 (before, only after the page had happened to be built again)
- [x] Opening the lyrics from the card in the player still hitched on Mark's phone on 2026-12-13, seen before 0.7.9 was out: measured again on a release build with long lines that wrap, while playing, against 0.7.8: on a busy emulator the counts of both overlap and show no clear difference; the page now grows out of the card and lands without a jump, also with chords; part of it was the sung line growing (below), fixed in 0.7.9 too; to see again on Mark's phone
- [x] In the lyrics page the progress bar doesn't follow the finger live when you drag it to another place, as the one in the player does (Mark, 2026-12-13): it only took taps; now it is the player's own line, the knob and the time follow the finger and wait for the player (or Sonos) to catch up after letting go
- [x] The sung lyric line grows, so words jump to the next line, and that drops a few frames too: keep every line the same size and give the sung line a bit more room above and below instead (Mark, 2026-12-13): every line is 20.7 now, in the card, on the page and with chords; the sung line gets 8 dp more above and below, which moves along with the song, and the list glides so its text stays where it was held

## Later
- [ ] Predictive back that follows the finger
- [x] Queue screen, lyrics
- [ ] Pause icon traced from Spotify (needs a playing screen)
- [ ] Release workflow, signing and the update card

## Artist page (Mark, 2026-12-10 and 11)
- [x] Popular in the real-world order: the server's top songs (Navidrome asks Last.fm), kept a week, the album under each song; Spotify, Deezer and Last.fm can't give play counts here (Spotify removed them in February 2026, Deezer needs an approved developer, Last.fm Pro)
- [x] The plays right under the picture, Songs and Albums tabs where Spotify has Follow, shuffle and play beside them (measured on Spotify Android)
- [ ] The same artist page on the Mac (the Mac session decides; the measurements are in the shared notes, ARTIESTCIJFERS.md)

## Away from home (Mark, 2026-12-12)
- [x] A Tailscale address beside the server's own (Settings, Account, Navidrome): the app asks the login address first and the Tailscale one when that doesn't answer, on every new network and when a call gets no answer; songs, covers, likes and playlists go the same way, the speakers keep the home address. Away from home a like said "didn't take the change", as the app only knew the home address
- [ ] The same second address on the Mac (the Mac session decides)

## Spotify on the phone (Mark, 2026-12-02)
- [x] Spotify songs in Search and the queue, played through the Spotify app (App Remote), mixed with your own songs; set up in numbered steps (beta)
- [ ] Spotify songs on a Sonos speaker, as the Mac does
