# Jarvis on TV: an Android TV overlay for a voice assistant

> Part of my homelab. See the overview: **[homelab-overview](https://github.com/nashibbhattrai766-max/homelab-overview)**

A small Android TV app that lets my [Jarvis voice assistant](https://github.com/nashibbhattrai766-max/jarvis-assistant) show things on the TV. When I ask the living-room speaker something about the TV, a card appears in the corner with Jarvis's words lighting up in time with the voice. It can show film and YouTube picks with posters, what's playing, and a full-screen homelab status scan. The remote's ★ button also works as a push-to-talk mic.

Tested on a Google TV box (Android TV 14).

<p align="center"><img src="images/tv-scan.png" width="820" alt="Server cluster scan on the TV"></p>

| All healthy | Something down |
|---|---|
| ![All servers online](images/tv-scan.png) | ![The NAS is stopped](images/tv-scan-alert.png) |

*"Hey Jarvis, scan the servers": the full-screen scan, with the spoken line lighting up at the bottom. Rendered from the app's built-in demo; server names are placeholders.*

---

## What it does

| Feature | How |
|---|---|
| **Spoken-reply cards** | Jarvis sends each phrase with "starts in X s, lasts Y s", so the words light up in sync with the speaker without any clock sync |
| **Picks and posters** | Film / series / YouTube suggestions shown as a row of cards; say a number to play one |
| **Homelab scan** | A full-screen status scan of every server, with a warning if one is down |
| **Ask with the remote** | Hold the ★ button: the app records through the remote's mic, sends it to Jarvis, and plays the reply through the TV's audio |
| **What's playing** | A notification listener tells Jarvis what's on (title, position) |
| **What's this?** | An accessibility service reads the words on screen, **only when asked**, so Jarvis can say what you're looking at. Nothing is stored |

### Picks, full screen

"Recommend something to watch" or "suggest some YouTube": Jarvis picks from what was watched before and shows the picks full screen while it reads them out. Say a number to play one.

| Stremio | YouTube |
|---|---|
| ![Stremio picks](images/tv-stremio-picks.png) | ![YouTube picks](images/tv-youtube-picks.png) |

*Titles and artwork are made up for these screenshots; the real screen shows real posters and thumbnails.*

The same TV can also be driven from the [TouchDeck](https://github.com/nashibbhattrai766-max/touchdeck) rooms page (sample data):

![TV remote on the deck](images/deck-tv-remote.png)

## How it talks to Jarvis

```mermaid
sequenceDiagram
  participant S as Speaker / remote
  participant J as Jarvis (PC)
  participant T as TV app :47830
  S->>J: "Hey Jarvis, recommend a film"
  J->>T: POST /v1/event (X-Jarvis-Token)  cards + timed phrases
  J-->>S: voice reply
  T->>T: words light up in time with the voice
  J->>T: GET /v1/now · GET /v1/screen (token)
```

| Endpoint | Auth | What |
|---|---|---|
| `GET /v1/ping` | none | Is it up and paired? (returns no secrets) |
| `POST /v1/event` | token | Show a card / phrases / scan |
| `GET /v1/now` | token | What's playing |
| `GET /v1/screen` | token | The words on screen right now |
| `GET /v1/mictest` | token | Result of the last remote-mic test |

The token is a random string from Jarvis's `config.json` (`tv_overlay.token`), given to the TV once over adb. Without it the app ignores everything except `/v1/ping`.

## Build and install

Needs Android Studio's SDK (or just the command-line tools) and JDK 17.

```powershell
git clone https://github.com/nashibbhattrai766-max/jarvis-tv-overlay tv   # inside your jarvis-assistant folder
cd tv
.\gradlew.bat assembleRelease          # -> app\build\outputs\apk\release\app-release.apk
```

Then, with **Wireless debugging** on in the TV's Developer options:

```powershell
cd ..                                   # the jarvis-assistant folder
.venv\Scripts\python tv\setup_tv.py <tv-ip>[:adb-port]
```

`setup_tv.py` connects over adb, installs the app, allows it to draw over other apps, pairs it with the token from `config.json` (never printed), checks it answers on port 47830, and switches the feature on in Jarvis's config.

`show_on_tv.py` shows real cards on the TV without the speaker, which is handy for testing layouts:

```powershell
.venv\Scripts\python tv\show_on_tv.py movies 4 christopher nolan
.venv\Scripts\python tv\show_on_tv.py demo
```

## Files

| Path | What |
|---|---|
| `app/src/main/java/.../OverlayService.java` | Foreground service, the tiny HTTP server on :47830, token check |
| `.../Overlay.java`, `assets/overlay.html` | The overlay window and the card / scan animations (a WebView) |
| `.../Listen.java`, `ListenActivity.java` | ★-button push-to-talk: record, send to Jarvis, play the streamed reply |
| `.../MediaWatch.java` | Notification listener: what's playing |
| `.../ScreenText.java` | Accessibility service: reads on-screen text only on request |
| `.../MainActivity.java` | Status screen: paired? overlay allowed? address, test button |
| `.../BootReceiver.java` | Starts the service after a reboot or update |
| `setup_tv.py`, `show_on_tv.py` | Install/pair helper and a test tool (run from the Jarvis folder) |

## Lessons learned

- **Android TV forgets "draw over other apps"** if the box reboots soon after you grant it. The setup script saves the setting straight away.
- **Don't sync clocks, send durations.** Sending "starts in 0.8 s, lasts 2.1 s" with each phrase keeps the words in sync with the speaker, even though the TV and PC clocks differ.
- **Read the screen only when asked.** The accessibility service does nothing until Jarvis requests the screen, and nothing is kept.

## License

MIT
