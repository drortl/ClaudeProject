# Wi-Fi Analyzer

Android app that shows the Wi-Fi channels around you on a graph (2.4, 5 and 6 GHz),
recommends the best channel for **your** network, and builds a heat map of the
signal around your flat.

## Features
- **My networks:** pick one or more of your SSIDs (menu → My networks). All of them are highlighted, left out of the interference count, and get their own channel advice; the heat map records the strongest of them at each spot.
- **Channels:** one hump per access point; height = signal (dBm), width = channel width
  (20/40/80/160/320 MHz). Your networks are the thick amber ones (★). The green zone is the
  recommended channel.
- **Recommendation:** for each allowed channel (or 40/80/160 MHz block, matching your router's
  width) the app adds up how much of the other networks' signal falls on it, in linear power,
  so one strong neighbour counts more than several faint ones. Your own SSID (all bands, mesh
  nodes) is left out. 2.4 GHz: only 1, 6, 11; partly overlapping neighbours count double.
  5 GHz: DFS channels (52–144) are marked and the best non-DFS choice is shown too.
- **Networks:** list of all access points with channel, band, width, security, Wi-Fi standard, BSSID, dBm.
- **Heat map:** create a survey with a floor plan picture (EXIF rotation handled) or a blank
  grid sized in meters. Stand somewhere, tap that spot, press *Measure here*.
  - Connected to your network: averages the link RSSI for 5 s (10 samples), not limited by scan throttling.
  - Not connected: averages up to 3 scans. If your network isn't found you can save the spot as "no signal" (-95 dBm).
  - Inverse-distance interpolation, green (strong) to red (weak); areas far from any point fade out.
  - Tap a point for details, long-press to delete, Undo, several surveys saved (compare before/after a change).
- Region: by default 5 GHz 36–64 / 100–140 and 6 GHz 1–93 (5925–6425 MHz) as used in Israel/Europe.
  Menu → *US channels* adds 5 GHz 144–165 and the full 6 GHz band.

## Android limits
- Needs **precise Location** (and *Nearby Wi-Fi devices* on Android 13+), and Location must be on.
- Android allows apps **4 scans per 2 minutes**. For live updates: Developer options →
  turn off **Wi-Fi scan throttling** (menu → *Scan throttling settings*). With throttling on the
  app scans every 30 s; without it every 6 s.
- 6 GHz needs a Wi-Fi 6E/7 phone on Android 11+.

## Build
GitHub Actions (`.github/workflows/build-apk.yml`) on every push to `wifi-analyzer`:
build → emulator smoke test (Android 14 and 8.0) → release **wifi-analyzer-latest** with
`WifiAnalyzer.apk`, also copied to the `apk-builds` branch.

Signed with the fixed key in `app/wifianalyzer.keystore`, so new builds install over old ones.

## Code map
| File | What it does |
|---|---|
| `WifiScanner.kt` | Periodic scans, results, connected-link RSSI, throttling/6 GHz support checks |
| `WifiNet.kt` | Scan result model, channel/frequency math, signal colors |
| `ChannelAdvisor.kt` | Channel blocks per band/width and interference scoring |
| `ChannelGraphView.kt` | Channel graph and dBm axis |
| `ChannelsPage.kt` | Band selector, graph, recommendation text |
| `NetworksPage.kt` | Access point list |
| `HeatmapView.kt` | Floor plan/grid, points, interpolated heat layer, legend |
| `HeatmapPage.kt` | Surveys: create, open, measure, undo, delete |
| `Measurer.kt` | One heat-map reading (link sampling or scans) |
| `Storage.kt` | Settings, survey JSON files, floor plan import |
| `MainActivity.kt` | Tabs, permissions, banners, network picker, menu |
