# Contributing

I develop Nestodo for my family and do not take issues or pull requests from others. To report a vulnerability, see [SECURITY.md](SECURITY.md).

## Setup

Install [Nix](https://nixos.org/) with flakes and [direnv](https://direnv.net/), then run `direnv allow` at the repo root, in `apps/cli`, in `apps/desktop` and in `apps/android`. Each directory loads its dev shell from `flake.nix` and installs the git hooks. Without direnv, use `nix develop`, `nix develop .#cli`, `nix develop .#desktop` or `nix develop .#android`.

- The root shell provides Node.js and pnpm. Run `pnpm install` at the root.
- pnpm in nixpkgs lags behind, so `nix/pnpm.nix` installs the official release binaries at the version of `packageManager` in `package.json`. Every Monday, `pnpm.yml` opens a pull request that moves it to the newest release that is 7 days old. To move to another version now, run **Update pnpm** under **Actions** with that version.
- The `cli` shell provides the Rust toolchain. The `desktop` shell provides Rust 1.100, which GPUI needs and nixpkgs does not make its default yet.
- The `android` shell provides the Android SDK, the emulator (on Apple silicon) and JDK 25, and writes the SDK path to `apps/android/local.properties`. Without direnv, run Gradle from `apps/android` as `nix develop ../..#android -c ./gradlew ...`.

## Build and test

| Command                                                                                                                                              | Purpose                                                              |
| ---------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------- |
| `nix flake check`                                                                                                                                    | run the formatters and git hooks over every tracked file, as CI does |
| `nix run --inputs-from . nixpkgs#gitleaks -- git --log-opts="--full-history --all --diff-filter=uxdb --diff-merges=first-parent" --redact --verbose` | scan every commit for secrets, as CI does                            |

### Web

Run these in `apps/web`.

| Command                                                   | Purpose                                                                |
| --------------------------------------------------------- | ---------------------------------------------------------------------- |
| `pnpm exec vp dev`                                        | serve the app at <http://localhost:5173>, signed in as `dev@localhost` |
| `pnpm exec void db generate`                              | generate a migration after changing `db/schema.ts`, then commit it     |
| `pnpm exec void prepare`                                  | generate `.void/`, which the type checks need                          |
| `pnpm exec tsc --noEmit && pnpm exec tsc --noEmit -p e2e` | type-check the app and the e2e tests                                   |
| `pnpm exec vp build`                                      | build the app                                                          |
| `pnpm exec vp test run`                                   | run the unit and e2e tests                                             |

CI runs `void prepare`, both type checks, `vp build` and `vp test run`.

### CLI

Run these in `apps/cli`.

| Command                                                              | Purpose                                                                                                       |
| -------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------- |
| `cargo clippy --locked --all-targets -- -D warnings`                 | lint, as CI does                                                                                              |
| `cargo test --locked`                                                | run the tests, as CI does                                                                                     |
| `NESTODO_E2E_BASE_URL=http://localhost:5173 cargo test -- --ignored` | run the end-to-end tests against `vp dev`                                                                     |
| `cargo run -- --base-url http://localhost:5173 list`                 | run a command against `vp dev`, without signing in, or set `NESTODO_BASE_URL` instead of passing `--base-url` |

CI also builds the Nix package with `nix build .#nestodo` on macOS (Apple silicon) and Linux (x86_64 and arm64), and pushes it to the `nestodo` Cachix cache from `main`.

### Desktop

The desktop app is built with [GPUI](https://www.gpui.rs) and runs on macOS. It is its own Cargo workspace, so its GUI dependencies stay out of the CLI's `Cargo.lock` and Nix package. Run these in `apps/desktop`.

| Command                                              | Purpose                                                                                                                        |
| ---------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------ |
| `cargo clippy --locked --all-targets -- -D warnings` | lint, as CI does                                                                                                               |
| `cargo test --locked`                                | run the unit tests and the UI tests, which drive the outline with simulated keystrokes against an in-memory server, as CI does |
| `cargo run`                                          | run the app                                                                                                                    |
| `./bundle.sh`                                        | build `target/release/Nestodo.app`                                                                                             |

The app asks for the address of your server on first launch. To use `vp dev`, start it in `apps/web` with `pnpm exec vp dev --host 127.0.0.1` and enter `http://127.0.0.1:5173`. The app accepts `http://` only for `localhost`, `127.0.0.1` and `[::1]`. `cargo run` and the installed app share the saved server.

CI runs the lint and the tests on macOS (Apple silicon). CI also builds the Nix package with `nix build .#nestodo-desktop`, and pushes it to the `nestodo` Cachix cache from `main`.

### Android

Run these in `apps/android`. The app asks for the address of your server on first launch.

| Command                                      | Purpose                                                        |
| -------------------------------------------- | -------------------------------------------------------------- |
| `./gradlew spotlessApply`                    | format Kotlin with ktfmt                                       |
| `./gradlew spotlessCheck test assembleDebug` | check the formatting, run the unit tests and build, as CI does |
| `./gradlew installDebug`                     | build and install on every connected device                    |
| `./gradlew installRelease`                   | the same, minified with R8 so it scrolls smoothly              |

The release build is signed with the debug key, so it installs over a debug build and keeps the sign-in. Set `ANDROID_SERIAL` to install on one device only.

#### Emulator

```sh
avdmanager create avd -n nestodo -k "system-images;android-37.0;google_apis;arm64-v8a"
emulator -avd nestodo
```

To use `vp dev` instead of production, start it with `pnpm exec vp dev --host 127.0.0.1` and enter `http://10.0.2.2:5173` as the server in a debug build on the emulator. Plain `vp dev` listens only on `::1`, which the emulator's `10.0.2.2` can't reach. Only a debug build accepts `http://`, and only for `10.0.2.2` and `localhost`.

## Rules

- Commit messages follow [Conventional Commits](https://www.conventionalcommits.org/), checked by the `commit-msg` hook. Scope them to the app, such as `feat(web)`, `fix(android)` or `build(nix)`, and say what changes for the user: `feat(web): expand or collapse a todo by clicking its bullet`.
- Name branches `<type>/<slug>` after the Conventional Commits type, for example `feat/collapse-todos`. `.github/labeler.yml` labels the pull request by it, and the label picks its section of the release notes.
- When a change is for the MCP server, scope it `feat(mcp)` and start the slug with `mcp-`, for example `feat/mcp-show-stats`. The pull request then goes under MCP in the release notes instead of Web.
- tagpr writes `CHANGELOG.md` and the version numbers of the CLI, the desktop app, the Android app and the MCP server. Do not edit them by hand.

## Making a change

Branch from `main` and open a pull request. A pull request:

- has a Conventional Commits title. Pull requests are squash-merged, so the title becomes the commit on `main` and the line in `CHANGELOG.md`.
- passes the checks above for every app it changes.

## Release

Merge the release pull request that [tagpr](https://github.com/Songmu/tagpr) keeps open. Label it `tagpr:minor` or `tagpr:major` for more than a patch release. `release.yml` then tags `vX.Y.Z`, deploys the web app to Cloudflare and publishes the GitHub release.

The deploy runs in the `Cloudflare` environment, which only `main` can deploy from. It needs the environment's secrets `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID`, `NESTODO_HOST` and `NESTODO_MCP_HOST`, and stops before deploying when `CLOUDFLARE_ACCOUNT_ID`, `NESTODO_HOST` or `NESTODO_MCP_HOST` is empty. The hosts are secrets so that the public workflow logs mask them.

The environment's secret `POSTHOG_PROJECT_TOKEN` is optional. Leave it empty to send nothing to PostHog and hide the usage analytics setting. When it is set, the server hands the token to the desktop and Android apps, and the web app sends page views and the apps send the screens they show, only for users who turned on **Send usage data** in **Settings**. The dev server and debug builds of the apps never send.

`void.lock.json` is not committed. Each deploy finds the D1 database `nestodo-db` by name in `CLOUDFLARE_ACCOUNT_ID` and creates it only when it does not exist, so renaming the database in Cloudflare or in `void.config.ts` starts from an empty one. Void keeps Durable Object migration history in the lock, so commit it again before adding a Durable Object.

Pictures members upload, such as profile pictures, are kept in the R2 bucket `nestodo-storage`, named in `void.config.ts`. Deploys do not create it, so create it once under **R2** in the `CLOUDFLARE_ACCOUNT_ID` account before the first deploy, with the automatic location and the Standard storage class, and leave its public access off, because the app reads and writes it only through the Worker. Renaming the bucket in Cloudflare or in `void.config.ts` points the app at a different one, so copy every object to the new bucket under the same key first; otherwise every member's picture goes back to the generic icon until they choose it again.

## Repository settings

The repository settings, labels, merge options, and Actions permissions are managed with [gh-infra](https://github.com/babarot/gh-infra) in `.github/infra.yml`. To change them, edit the file, review the difference with `gh infra plan .github/infra.yml`, and apply it with `gh infra apply .github/infra.yml`. Applying needs admin access to the repository.

gh-infra creates the `Cachix`, `Cloudflare` and `Update` environments and limits them to `main`, but does not manage secrets or variables. Set them on GitHub, in **Environments** under the repository's **Settings**. The `Cachix` environment needs the secret `CACHIX_AUTH_TOKEN`, a token that can push to the `nestodo` Cachix cache. The `Update` environment needs the secrets `UPDATE_APP_CLIENT_ID` and `UPDATE_APP_PRIVATE_KEY`, the client ID and a private key of a GitHub App installed on the repository with read and write access to contents and pull requests. `pnpm.yml` opens its pull requests as that App, so that CI runs on them.
