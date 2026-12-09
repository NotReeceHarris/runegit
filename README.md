# RuneGit

A RuneLite plugin that records what you do in Old School RuneScape — **Grand Exchange flips and profit**, XP, kills and
loot, steps, position, stats, gear, net worth — as plain JSON files, and commits them to a git repository.

Built for flippers: every GE fill is recorded, buys are matched to sells (FIFO) into **flips with profit, GE tax, ROI and
hold time**, and everything is rolled up per day, per hour and lifetime.

> **Status:** the logic is covered by 84 automated tests (GE tracking, flip matching, tax, storage, and the GitHub sync
> against a mock of the GitHub API). It has **not been run inside the live game client** yet — see
> [First run](#first-run--what-to-check-in-game).

## What it records

| Thing | Where | Notes |
|---|---|---|
| GE offers & fills | `days/*.json` → `geOffers`, `geFills` | Every partial fill, with item, qty, gross gp, offer price, slot, offer id |
| Flips | `days/*.json` → `flips`, `flipItems` | FIFO-matched: avg buy/sell, tax, profit, ROI %, hold seconds |
| Unmatched sales | `unmatchedSales` | Sold on the GE with no tracked buy. **Not counted as profit** |
| XP / levels | `skills`, `events` (`LEVEL_UP`) | Gained per skill per day, plus hourly buckets |
| Kills & loot | `loot` | Source, kills, every item with GE value |
| Steps, teleports, play time | `summary`, `hourly` | Steps = tiles moved per tick (walk 1, run 2); bigger jumps count as teleports |
| Position trail | `positions` | Sampled every N seconds, only when you moved |
| Deaths, pets, collection log, quests, clues, boss KC | `events`, `totals.killCounts` | From game messages |
| Net worth | `wealth` | Inventory + equipment + bank + value tied up in GE slots |
| Character snapshot | `snapshot.json` | Levels, vitals, position, gear, inventory, GE slots, account type |
| Bank | `bank.json` | Whenever you open it, sorted by value |
| Quests | `quests.json` | Only changes when a quest state changes |

### Repo layout

```
<folder-in-repo>/            (optional, set in settings)
  <AccountName>/
    snapshot.json            latest state of the character
    totals.json              lifetime aggregates (profit, kills by source, xp by skill, KC, ...)
    ge_state.json            GE slot memory + open buy lots (keep this: it is what makes flips match across restarts)
    bank.json   quests.json
    days/
      2026-12-09.json        one file per day: summary + everything that happened
```

All timestamps are UTC ISO-8601. All gp values are whole coins. See a real sample day file in the test
`EndToEndTest` output.

## Setup

1. **Create a private repository** on GitHub (e.g. `osrs-data`). Private matters: the data includes your position and
   wealth. The *Test connection* button warns if the repo is public.
2. **Create a token**: GitHub → Settings → Developer settings → *Fine-grained personal access tokens* → limit it to
   that one repository → *Repository permissions → Contents: Read and write*.
3. In RuneLite open the **RuneGit** plugin settings:
   - **Git repository** section: tick **Push to git**, set **Repository** (`owner/name`), **Branch**, **Access token**.
   - Prefer not to store the token in your RuneLite profile? Leave the field empty and set the `RUNEGIT_TOKEN`
     environment variable instead.
4. Open the RuneGit side panel (the branch icon) → **Test connection**, then **Sync now**.

Data is **always written locally first** (`~/.runelite/plugin-data/runegit/data`); git push is optional and off by
default. If a push fails (offline, bad token), nothing is lost — the next push sends whatever differs.

### How pushing works

No git installation is needed. The plugin talks to the GitHub REST API: one commit per push containing only the files
that changed since the last push (compared by git blob hash), fast-forwarded onto your branch. If the branch moved in
the meantime it retries on top of the new head. A missing branch is created from the default branch; an empty repo is
initialised. It pushes every N minutes (default 10), when you log out, and when you press *Sync now*. Nothing changed =
no request, no commit.

Works with GitHub Enterprise Server via the **API base URL** setting (must be https).

## Settings

- **Git repository** — push on/off, repo, branch, token, folder in repo, push interval, commit author, API base URL.
- **Tracking** — toggles for GE, XP, loot, steps, position trail (+ interval), events, bank, quests; snapshot interval;
  day boundary (local time or UTC, which matches the game's daily reset).
- **Flipping** — *Deduct GE tax* and *GE tax rate* (default 2%).

## Running it (development client)

Requires JDK 11+. From this folder:

```powershell
./gradlew run
```

This starts a RuneLite client in developer mode with the plugin loaded. To log in with a Jagex account in that client,
follow RuneLite's guide: <https://github.com/runelite/runelite/wiki/Using-Jagex-Accounts>.

```powershell
./gradlew test        # run the unit tests
./gradlew build       # compile + test
```

Note: RuneLite's developer mode only works when started from the IDE/Gradle like this, not from the normal launcher,
so this plugin is a "run it yourself" tool. It is **not suitable for the RuneLite Plugin Hub**: pushing player data to a
user-chosen server is exactly what the hub's rules prohibit.

## First run — what to check in game

These are the things only a real session can confirm:

1. **GE tax assumption.** The plugin assumes the total the game reports for a *sell* offer is **before** tax and
   subtracts an estimate. After your first sell, compare the coins you actually collect with `geFills[].total` minus
   `tax`. If the game's total already has tax taken out, untick **Deduct GE tax**. (RuneLite's own source doesn't say
   either way, and the wiki page I could read didn't settle it.)
2. **Tax rate and exemptions** are from the OSRS wiki as of this writing and Jagex changes them; the rate is a setting,
   the exempt-item list is in `GeTax.java`.
3. **Loot** comes from RuneLite's built-in **Loot Tracker** plugin (it republishes every kind of loot as one event).
   Keep that plugin enabled, or `loot` stays empty.
4. **Existing offers on first login.** Offers already in your GE slots when you first enable the plugin are recorded as
   `SEEN`, and any fills they already have are counted and flagged `"offline": true`. A *sell* with no tracked buy
   lands in `unmatchedSales`, not in profit.
5. **Steps** are counted from tile movement per game tick; teleports/instance jumps are counted separately.

## Known limitations

- Flips are matched **FIFO per item**. Items you buy on the GE and then *use* instead of selling stay as open lots and
  will be matched against a later sale, skewing that flip. (Open lots are in `ge_state.json`.)
- Trading done while the plugin wasn't running or on another client is only seen if it shows up in the slot state at
  your next login (flagged `offline`); offers collected before you log in elsewhere can't be seen.
- Multiple machines: each keeps its own local state and they all push to the same repo paths, last push wins. Use one
  machine, or a different **Folder in repo** per machine.
- XP gained while the plugin wasn't running is not counted as a gain (it's baselined at login); `snapshot.json` still
  has your total XP.
- The access token lives in your RuneLite profile config on disk (masked in the UI). Use the `RUNEGIT_TOKEN` env var if
  you sync RuneLite profiles to the cloud.

## Project layout

```
src/main/java/com/runegit/
  RuneGitPlugin.java      event wiring, lifecycle, background loop
  RuneGitConfig.java      the settings page
  RuneGitPanel.java       side panel (today's numbers, Sync / Test buttons)
  SnapshotBuilder.java    reads game state (snapshot, wealth, bank, quests)
  MovementTracker.java    step / teleport counting
  ge/                     GeTracker (slot diffing), FlipLedger (FIFO), GeTax
  data/                   Models (the JSON schema), AccountSession (day/totals), DataStore (atomic files)
  sync/                   GitHubClient (Git Data API), SyncManager (what needs pushing)
```

License: BSD 2-Clause (see `LICENSE`).
