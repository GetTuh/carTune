# Notes for agents working on carTune

carTune is a car head-unit build of OpenTune (upstream: `yyan115/tidal-app`, remote `upstream`).
App id `app.cartune`.

## Releasing

- ALWAYS bump the version when releasing. Never re-use a version number.
- Steps:
  1. Pick a version higher than the latest GitHub release (`gh release list -R GetTuh/carTune -L 1`).
  2. Write it to `VERSION` and commit it to `main`.
  3. Dispatch the release workflow with the same version:
     `gh workflow run car-release.yml -R GetTuh/carTune -f version=<version>`
- The workflow (`.github/workflows/car-release.yml`) builds the signed release APK and publishes the `v<version>` GitHub release.

## Upstream

- Merge or cherry-pick from `upstream/main` only when the changes make sense for the car build. Keep the fork's car changes.
