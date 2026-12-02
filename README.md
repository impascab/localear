# LocalEar

<img src="app/src/touch/res/drawable-xxhdpi/app_banner.png" width="480" alt="LocalEar: music visualizer, stays on your TV">

**A music visualizer for your TV that listens to the room.** It hears music through the TV's built-in microphone and turns it into visuals: MilkDrop presets, plus a few styles of our own. Free, open source, no account, and **no internet access at all**.

**[Download the latest version](https://github.com/impascab/localear/releases/latest)**

Powered by [projectM](https://github.com/projectM-visualizer/projectm). LocalEar is a fork of [ProjectM TV](https://github.com/johnneerdael/ProjectM-Android) by John Neerdael. Unofficial: not affiliated with or endorsed by projectM or ProjectM TV. Our own styles are original work; they're inspired by the feel of classic console music visualizers but use no code, firmware or assets from them.

**To the ProjectM TV and projectM maintainers:** you're welcome to take any of LocalEar's features into your apps, whole or in part, with no need to ask: the microphone gain, the styles, anything useful. If you'd like help adapting one, or a pull request, open an issue here and I'll gladly do it. If ProjectM TV ends up covering what LocalEar adds, I'll archive this repository and point people to yours.

> [!NOTE]
> All the code in this fork was written by Claude (Anthropic's AI). I tested it on a physical TCL 65M8L Pro (Mali-G52 GPU, Android 14), with music from the TV and from a speaker in the room.

## Why LocalEar exists
I wanted the TV to react to whatever music is playing in the living room, from a speaker, a phone or a record player, without signing in to anything or sending sound anywhere. ProjectM TV was the best base for that, but on my TV its microphone input said "Unavailable", and the TV's quiet microphone barely moved the visuals. LocalEar fixes that, adds a few calmer styles of our own, and removes internet access completely.

## What it does
- **Listens to the room:** music from any speaker, phone or record player near the TV, through the TV's own microphone. Or pick **TV playback** to follow what the TV itself plays.
- **Hears quiet music:** the TV's microphone is very quiet, so LocalEar turns it up automatically and ignores the room's background noise. **Mic sensitivity** (Low, Auto, High, Max) helps in very quiet or very loud rooms.
- **120 MilkDrop presets:** well-rated presets from the *Cream of the Crop* collection, each checked to hold 30 fps at 720p on a TV.
- **Our own styles:** Star Swirl, Valley, Cozy Fire and Retro Snow Globe. They go calm when the room is quiet and come alive with music.
- **Mix them:** set **Visualizer** to MilkDrop, Our styles, or Mixed (our styles between presets).
- **Private:** see [Privacy](#privacy).

## What's different from ProjectM TV
| Change | Why |
|---|---|
| Automatic microphone gain with a noise gate, and **Mic sensitivity** | The TV's mic delivers music around -70 dBFS; without the gain, presets get silence |
| Uses the microphone even when the TV doesn't declare one | My TCL 65M8L Pro has a working mic but doesn't list it, so the original said "Unavailable" |
| 540p and 900p resolution steps | 900p runs at full frame rate on a Mali-G52 where 1080p can't; 540p is a lower step for slower TVs |
| **Our styles** engine, music analysis and four styles | Calm, music-aware scenes that sleep in a quiet room |
| No internet: no `INTERNET` permission, no updater, no custom pack upload | Privacy by design; updates are installed by hand |
| A curated 120-preset bundle, the LocalEar name and logo | A smaller app, and a clearly separate project |

The mic gain, the microphone check and the 900p step were offered back to ProjectM TV in [issue #95](https://github.com/johnneerdael/ProjectM-Android/issues/95).

## Our styles
| Style | What you see |
|---|---|
| Star Swirl | Stars stream out of a glowing core; kicks push them forward, big moments burst into colour |
| Valley | A flight over mountains: misty grey-blue dusk when quiet; tall peaks, rich colour and rolling waves with music |
| Cozy Fire | A Christmas fireplace: embers when quiet, a full fire, candles and coloured lights with music |
| Retro Snow Globe | A PS1-style snow globe with a cabin: asleep in silence, lights switch on one by one when music starts |

| Star Swirl | Valley |
|---|---|
| <img src="docs/screenshots/star-swirl.jpg" width="400" alt="Star Swirl: stars streaming out of a glowing core"> | <img src="docs/screenshots/valley.jpg" width="400" alt="Valley: a flight over amber mountains"> |
| **Cozy Fire** | **Retro Snow Globe** |
| <img src="docs/screenshots/cozy-fire.jpg" width="400" alt="Cozy Fire: a fireplace with Christmas lights"> | <img src="docs/screenshots/snow-globe.jpg" width="400" alt="Retro Snow Globe with music: lights on, snow and chimney smoke"> |

The Retro Snow Globe in a quiet room, and the settings panel over Cozy Fire:

<img src="docs/screenshots/snow-globe-quiet.jpg" width="400" alt="Retro Snow Globe in a quiet room: dark blue night, lights off"> <img src="docs/screenshots/settings.jpg" width="400" alt="The settings panel: audio input, mic sensitivity, visualizer and more">

All screenshots are from a TCL 65M8L Pro.

## Will it work for me?
| You need | Details |
|---|---|
| TV | Android TV or Google TV with a **built-in microphone** (or use TV playback instead). **Tested only on a TCL 65M8L Pro** (Mali-G52, Android 14). Tried another TV? [Tell us if it works](https://github.com/impascab/localear/issues/new/choose) and I'll add it here. |
| Speed | On that TV, our styles and most presets run at 30 fps. Each style lowers its internal resolution automatically when a TV is slower. |
| Android | 5.0 or newer with OpenGL ES 3.0. At least 2 GB of RAM is recommended. |

Phones and tablets work too, but LocalEar is made for TVs.

## Privacy and security
- **No internet permission.** Android itself blocks LocalEar from any network, so nothing can be sent or received, even if a bug were found.
- **Nothing is recorded.** Sound is analysed on the TV, in memory, and thrown away.
- **The microphone is only on while LocalEar is open** on screen. Leave the app and it stops listening.
- No account, no ads, no tracking, nothing sent to Android backup.

Your TV may show a small microphone light in a corner while LocalEar listens. That's Android's own privacy indicator; apps can't hide it.

**What LocalEar can access:**
| Permission | Used for |
|---|---|
| Microphone (`RECORD_AUDIO`) | Hearing the music. Asked the first time you open the app |
| Foreground service, media projection | **TV playback** only: Android asks each time, and shows that the screen's sound is being captured |
| Notification access (optional, you grant it in Settings) | **Track display**: the playing song's title and cover. Off unless you turn it on |

- **Open source:** every line is in this repository; build it yourself with the commands below if you prefer not to install a downloaded APK.
- **Check the signature** of an update before installing it (`apksigner verify --print-certs LocalEar.apk`): it should match the version you have.
- Found a security problem? Please report it privately through GitHub's *Report a vulnerability* on this repository, not in a public issue.

## Install
1. Download `LocalEar.apk` from [Releases](https://github.com/impascab/localear/releases/latest).
2. Copy it to the TV and install it (with a file manager, or from a computer: `adb install LocalEar.apk`).
3. Open LocalEar and allow the microphone when asked.

LocalEar doesn't update itself (it can't go online). To update, install the newer APK the same way; your settings stay.

## Remote control
| Key | Action |
|---|---|
| Right, Next, Fast forward | Next preset or style |
| Left, Previous, Rewind | Previous preset or style |
| Up, Down, Info | Show the current track again (with notification access) |
| Center, Enter, Menu | Open the settings panel |
| Back | Exit the app |

In the panel, Up and Down move between rows, Left and Right change a value, and Center runs an action. The panel hides itself after 10 seconds.

## Settings
| Setting | Values | Default |
|---|---|---|
| Audio input | Microphone; TV playback (Android 10+, Android asks each time) | Microphone |
| Mic sensitivity | Low, Auto, High, Max. The automatic gain stays on; this sets how far above the room's background noise sound must be to count as music | Auto |
| Visualizer | MilkDrop, Our styles, Mixed | MilkDrop |
| Auto change | Off, On | On |
| Preset mood | Narrow the presets by energy, brightness, colour, movement or style | All presets |
| Preset duration | 10 to 90 s | 30 s |

*Advanced* has resolution, frame rate, detail, transitions and diagnostics; *Track display* shows the playing track's cover and title (needs notification access, optional).

## If something goes wrong
| Problem | Try this |
|---|---|
| Visuals don't react | Turn the music up, move the speaker closer, or set **Mic sensitivity** to High |
| Visuals move with no music | Set **Mic sensitivity** back to Auto (Max reacts to room noise too) |
| No sound detected at all | Check the microphone permission in the TV's app settings; some TVs only have a mic in the remote, which apps can't use |
| Stutters | MilkDrop presets: set *Advanced › Resolution* to 720p. Our styles ignore that setting: they lower their own resolution and leave out a style that stays too slow; a lower *Advanced › Frame rate* helps them |

## Get involved
LocalEar grows with the people who use it. You're very welcome to:
- **Report a bug**: [open an issue](https://github.com/impascab/localear/issues/new/choose) with your TV model, Android version and what happened (a photo or a short video helps).
- **Ask for a feature or a change**: open an issue and describe what you'd like, for example a new style or support for your TV.
- **Make it your own**: fork the repository, change it and share your version under its licence.
- **Send your code**: open a pull request. If it works well on real hardware and fits, we'll merge it into LocalEar. Please say which TV you tested it on.

## For developers
```bash
git clone --recurse-submodules https://github.com/impascab/localear.git
./gradlew :app:assembleRelease -PandroidTouchscreen=true   # LocalEar APK
./gradlew testDebugUnitTest                                # JVM tests
```
- **Engine:** projectM from the submodule `third_party/projectm` plus the patch series in [`tools/projectm-patches/`](tools/projectm-patches), as in ProjectM TV. Never edit the submodule; add a patch.
- **Our styles** ship ready-made in `app/src/main/assets/modes/` (shaders, textures and `modes.json`) and run in a small GLES 3.0 engine next to projectM (`core/src/main/java/nl/neerdael/projectm/core/modes/`).
- **Presets:** `-PprojectmPresetSet=full` bundles the full collection instead of the curated 120 ([list](tools/preset-distribution/top100.txt)).

## Credits
- [ProjectM TV / ProjectM-Android](https://github.com/johnneerdael/ProjectM-Android) by John Neerdael: the app LocalEar is built on (LGPL 2.1)
- [projectM](https://github.com/projectM-visualizer/projectm), the visualization engine (LGPL 2.1)
- [xCrash](https://github.com/iqiyi/xCrash), local native crash capture (MIT)
- *Cream of the Crop* presets, curated by Jason Fletcher (ISOSCELES), via [presets-cream-of-the-crop](https://github.com/projectM-visualizer/presets-cream-of-the-crop), and the authors of the MilkDrop presets
- Textures and models for our styles: [Poly Haven](https://polyhaven.com), the [Kenney](https://kenney.nl) Holiday Kit and [Quaternius](https://quaternius.com) models (all CC0)

Sources and licences are listed in [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md).

## License
The app's code is licensed under the GNU Lesser General Public License, version 2.1; see [LICENSE](LICENSE), as in projectM and ProjectM TV. The bundled presets and textures are distributed under CC0 1.0 ([LICENSES/CC0-1.0.txt](LICENSES/CC0-1.0.txt)).
