# Nova Navigation

Android driving navigation assistant (phone). Waze-style map: all roads visible, the confirmed route in colour, alternatives in grey.

## Plan (stages)
1. Base app: map, GPS position, Settings (Map provider, Mapbox token) - **current**
2. Routing: destination search, coloured route and grey alternatives
3. Turn-by-turn voice (English, Arabic, French), rerouting, roundabout and junction view
4. Live traffic, speed limits, over-speed and camera/hazard alerts
5. Providers: TomTom, Google, OpenStreetMap
6. Saved places, trip history and reports
7. Ask AI assistant
8. Offline maps and password-locked backup

## Keys
No API key is stored in this repo. Enter your Mapbox **public** token (pk.…) in the app: Settings.

## Build
Push to `main` builds the APK on GitHub Actions and publishes a `build-N` release.
