![Olauncher](https://repository-images.githubusercontent.com/278638069/db0acb80-661b-11eb-803e-926cae5dccb4)


# Olauncher | Minimal AF Launcher
AF stands for Ad-Free! :D

[<img src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png"
    alt="Get it on Play Store"
    height="80" align="middle">](https://play.google.com/store/apps/details?id=app.olauncher)
[<img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png"
    alt="Get it on F-Droid"
    height="80" align="middle">](https://f-droid.org/packages/app.olauncher)
[<img src="https://gitlab.com/IzzyOnDroid/repo/-/raw/master/assets/IzzyOnDroidButtonGreyBorder_nofont.png"
    alt="Get it on IzzyOnDroid"
    height="54" hspace="13" align="middle">](https://apt.izzysoft.de/packages/app.olauncher)

### Install using [Play Store](https://play.google.com/store/apps/details?id=app.olauncher), [F-Droid](https://f-droid.org/packages/app.olauncher), [IzzyOnDroid](https://apt.izzysoft.de/packages/app.olauncher) or the [latest APK](https://github.com/tanujnotes/Olauncher/releases/).

- To maintain the simplicity of the launcher, a few niche features are available but hidden.

- Please check out the **[About](https://tanujnotes.substack.com/p/olauncher-minimal-af-launcher?utm_source=github)** page in the Olauncher settings for a complete list of features and **FAQs**.

---

# 💻 term_lunch | Terminal Minimal Launcher

**term_lunch** is an advanced terminal-enhanced edition of Olauncher, blending ultra-minimalist Android navigation with a real native command-line interface, live resource monitoring, cyber animations, and fast keyboard bindings.

<p align="center">
  <img src="docs/screenshots/terminal_launcher.png" width="30%" alt="Terminal Launcher Home" />
  <img src="docs/screenshots/terminal_status.png" width="30%" alt="Live System Status & Processes" />
  <img src="docs/screenshots/terminal_music.png" width="30%" alt="Terminal Music Player" />
</p>

## 🚀 Key Features

### 1. ⚡ Live Hacker Animation (`hackanim`)
- **Cinema-Grade Cyber Intrusion HUD**: Experience high-tech Hollywood-style live hacking animations directly on your terminal home screen.
- **Multiple Visual Modes**:
  - `hackanim`: Full cyber breach console with live payload injection, spinning breach status, memory hex dumps, and rotating intrusion logs.
  - `hackanim matrix` (or `matrix` / `cmatrix`): Cascading digital rain with randomized matrix characters.
  - `hackanim brute`: Cryptographic key cracking stream with mutating hashes and speed meters.
- **Instant Exit**: Exit cleanly at any time by pressing **`ESC`**, **`Ctrl + C`**, or typing **`q`** / **`exit`**.

### 2. ⌨️ Keycap Quick-Launch App Bindings
- **Hold-to-Launch**: Bind any key on your keyboard to instantly launch an application by holding the key down (~350ms):
  - `keycap set <key> <app>` (e.g. `keycap set f facebook`, `keycap set c chrome`)
  - `keycap list` — List all active bindings
  - `keycap unset <key>` — Remove a key binding
  - `keycap clear` — Clear all bindings
- Normal typing remains instant with zero latency; holding down deletes the typed character, triggers haptic feedback, and launches the app immediately.

### 3. 📊 Real-Time System Stats HUD & Process Monitor
- **Top Bar System Monitor**: Live CPU %, GPU %, RAM %, and today's total Screen Time displayed right next to the clock.
- **Interactive `status` / `stats` Command**:
  - Visual resource bars for CPU load, GPU 3D engine, RAM allocation, and screen time limit.
  - Real-time Running Processes table querying active foreground apps, services, and today's screen time.
  - Refresh updates live every 1.2s; exit seamlessly with **`ESC`** or **`q`**.

### 4. ♫ In-Terminal Music Player (`music` / `mp`)
- Full interactive audio player rendered directly inside the terminal interface.
- Play, pause, next/prev track, interactive seek slider, queue list, shuffle, and repeat modes.
- Supports background playback via Musicolet or standalone audio backend.

### 5. ⌨️ Custom Terminal Keyboard & Adaptive Gboard Insets
- **Built-in Hacker Keyboard**: Fast haptic keys with dedicated `ESC`, `CTRL`, `TAB`, repeating arrow keys (`▲`, `▼`, `◀`, `▶`), `|`, `~`, and tap-and-hold symbols.
- **Gboard Inset Following**: Seamlessly lifts the terminal input and suggestion row above Gboard / system soft keyboards using dynamic WindowInsets (`adjustResize`).

### 6. 🔔 Live In-Terminal Notification Center & Quick Reply
- **Color-Coded Badging**: Live notification feed with distinctive brand neon colors (WhatsApp, YouTube, Telegram, Messages, Discord, Instagram).
- **In-Terminal Quick Reply**: Reply to incoming messages directly without opening apps:
  - `reply <message>` (or `r <msg>`) — Quick reply to latest incoming message.
  - `reply <id> <message>` — Reply to a specific notification by ID.
  - `saved [n]` — View persistent notification archive.

### 7. 🎨 24 Diverse Terminal Themes
- Full theme suite with instant hot-reloading:
  - Hacker (Matrix Green), Cyberpunk, Dracula, Synthwave, Tokyo Night, Nord, Gruvbox, Solarized Dark/Light, One Dark, Retro Amber, Ocean, and more.
  - Accessible via `theme <name>` command or Settings.

### 8. 🛠️ Command Reference Guide
| Command | Description | Example |
| :--- | :--- | :--- |
| `hackanim [mode]` | Live hacker animation (cyber, matrix, brute). Exit on `ESC` | `hackanim matrix` |
| `keycap set <k> <app>` | Assign keyboard key to launch app on hold | `keycap set f facebook` |
| `stats`, `status` | Real-time CPU, GPU, RAM & running processes | `status` |
| `music [cmd]` | In-terminal interactive music player | `music` |
| `call <name\|num>` | Place phone call directly | `call Mom` |
| `callb <name\|num>` | Call via Brilliant Connect | `callb Sam` |
| `wa call <name>` | Start WhatsApp voice call | `wa call Alex` |
| `wa msg <name> <msg>` | Send WhatsApp message directly | `wa msg Alex Hello` |
| `reply <msg>`, `r <msg>`| Quick reply to notification | `r On my way!` |
| `pin <app>` | Pin app to quick suggestion bar | `pin Chrome` |
| `apps [query]` | List all installed applications | `apps note` |
| `open <app>` | Launch an application by name | `open Camera` |
| `chrome <url>` | Open URL in Google Chrome | `chrome github.com` |
| `theme <name>` | Switch terminal color theme | `theme cyberpunk` |
| `battery` | Display detailed battery hardware metrics | `battery` |
| `device`, `uname` | Hardware specifications & system info | `device` |
| `mode <gui\|cli>` | Switch between Terminal and GUI mode | `mode gui` |
| `help` | Full terminal manual and shortcut guide | `help` |
| `clear`, `cls` | Clear terminal log output | `clear` |

---

License: [GNU GPLv3](https://www.gnu.org/licenses/gpl-3.0.en.html)

Contact: [X/Twitter](https://x.com/tanujnotes) • [Reddit](https://reddit.com/user/tanujnotes/) • [Bluesky](https://bsky.app/profile/tanujnotes.bsky.social)

##

### My other apps:

- [Pro Launcher](https://play.google.com/store/apps/details?id=app.prolauncher) - Pro version of Olauncher with extra features like widgets, weather, folders, etc.

- [Note to Self](https://play.google.com/store/apps/details?id=com.makenotetoself) - Free and [open source](https://github.com/jeerovan/ntsapp) notes app with chat like interface and end-to-end encryption.

- [Pentastic](https://play.google.com/store/apps/details?id=app.pentastic) - Minimal todo lists. Free and [open source](https://github.com/tanujnotes/Pentastic).

##

### Help me get a new phone for testing:

[<img src="https://img.buymeacoffee.com/button-api/?emoji=&slug=tanujnotes&button_colour=FFDD00&font_colour=000000&font_family=Cookie&outline_colour=000000&coffee_colour=ffffff"
    alt="Get it on Play Store"
    height="80">](https://www.buymeacoffee.com/tanujnotes)

Thank you!
