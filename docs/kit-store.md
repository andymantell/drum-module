# Kit store

Kits > Store lists free SFZ drum kits the app can download and install by itself.
The catalogue is `app/src/main/java/dev/drummodule/proto/KitCatalog.java`. The
installer (download, resume, checksum, unpack, manifest) is `KitInstaller.java`, the
screen is `KitStorePanel.java`, and downloads in progress are tracked by
`KitDownloads.java` (shared with the reverb spaces store).

## How an install works

1. Download to `kits/.store/<id>.part`. A dropped or dead connection (no data for 30 s,
   a network change, a server error) is retried on its own up to five times, resuming
   with an HTTP Range request. After that, or after Cancel, tapping the button again
   resumes it. GitHub snapshot zips (below) are generated on the fly, so they can't be
   resumed: they aren't retried and restart from zero.
2. If the catalogue has a SHA-256 for the file, check it. A mismatch deletes the file.
3. Unpack into `kits/.store/<id>.unpack/`: zip with Android's built-in `ZipFile`,
   `.tar.bz2` with Apache Commons Compress. Optionally strip one top-level folder.
   Paths that would escape the folder are refused.
4. Run the source's extra steps: copy files (Karoryfer e-kit programs) and text edits
   (Swirly's hi-hat pedal direction). An edit whose text isn't found fails the install.
5. Check every listed kit `.sfz` exists, write a `.kitstore` manifest, rename the folder
   to `kits/store-<id>/`, delete the download.

The Installed list shows only the `.sfz` files named in a store kit's manifest, with
friendly names. Big kits ship hundreds of helper `.sfz` files (mappings, keymaps) that are
not meant to be loaded on their own. Kits imported by hand are listed as before.

Before starting, the app checks free space (download + unpacked size + 200 MB, plus what
downloads already running still need) and asks before downloading more than 50 MB on a
metered connection.

## Downloads in the background, several at once

Any number of kits and reverb spaces can download at the same time. On Android 14 and
later each one is a [user-initiated data transfer job](https://developer.android.com/develop/background-work/background-tasks/uidt)
(`KitDownloadJob.java`): Android keeps it running with the app in the background or
closed, lists it in the notification shade with its progress, and if it has to stop it
(lost network, say) runs it again later, resuming from the `.part` file. The card then
reads "Waiting for a network" or "Paused · resumes by itself". On Android 10 to 13 the
download runs on a thread in the app, kept alive by the app's foreground service.

The store cards read the download's state when they are shown and listen for changes,
so coming back to the app shows where each download has got to. Before 1.8.3 the
download ran on a thread tied to the store screen, one at a time, with a 60 s read
timeout and no automatic retry: after backgrounding the app on the Oppo (Android 17),
the progress bar stopped moving (reported 2026-12-14; whether the thread was frozen or
the connection died was not confirmed on the phone).

## Catalogue (checked 2026-12-14)

| Kit | Source and recipe | Licence | Download | Checked |
|---|---|---|---|---|
| AVL Black Pearl, Red Zeppelin, Blonde Bop, Blonde Bop HR | bandshed.net `AVLDrumkits_SFZ/*.zip`, one folder inside | CC BY-SA 3.0 (bandshed.net/avldrumkits) | 14 to 22 MB each | SHA-256, install test, sfizz load |
| Salamander Drumkit | archive.org `SalamanderDrumkit/salamanderDrumkit.tar.bz2`, files at the root | CC BY-SA 3.0 (archive.org metadata) | 370 MB, 479 MB unpacked | SHA-256, install test, sfizz load |
| Big Rusty Drums | GitHub release zip, sfzinstruments/karoryfer.big-rusty-drums v1.100 | CC0 1.0 (LICENSE in the zip) | 591 MB, 697 MB unpacked | SHA-256, install test, sfizz load |
| Swirly Drums | GitHub release zip, karoryfer.swirly-drums v1.104 | CC0 1.0 | 828 MB, 1.7 GB unpacked | SHA-256, install test, sfizz load |
| Unruly Drums | GitHub release zip, karoryfer.unruly-drums v1.100 | CC0 1.0 | 645 MB, 777 MB unpacked | SHA-256, install test, sfizz load |
| DrumGizmo MuldjordKit | snapshot zip of sfzinstruments/DrumGizmo.MuldjordKit at fc16571 | CC BY 4.0 | about 340 MB | sfizz load (from a git clone) |
| Naked Drums | snapshot zip of sfzinstruments/WilkinsonAudio.NakedDrums at 407732a | CC BY 4.0 | about 1.2 GB | sfizz load (from a git clone) |
| Sam's Sonor | snapshot zip of sfzinstruments/SamsSonor at ef3e320 | CC BY-SA 4.0 | about 36 MB | sfizz load (from a git clone) |
| Virtuosity Drums | GitHub release zip, sfzinstruments/virtuosity_drums v0.925; copies `02-full-kit.sfz` to `02-full-kit-ekit.sfz` and edits it (see below) | CC0 1.0 (versilian-studios.com, LICENSE) | 1.14 GB, 1.4 GB unpacked | SHA-256, install test, sfizz load and ring times on the installed copy (2026-12-14) |
| SM Drums | snapshot zip of sfzinstruments/SMDrums at 32cfbff (the authors' Sforzando version) | Free: the authors' site (smmdrums.wordpress.com) names no licence; sfzinstruments lists it as public domain | about 3.4 GB, 3.4 GB unpacked | install test from a `git archive` of that commit, sfizz load and ring times on the installed copy |

"sfizz load" means the kit's listed `.sfz` files were loaded with the same sfizz commit
the app uses (f9336e5), built for Linux: every file loaded with no parse errors, had
regions, and produced sound when notes 35 to 59 were played. "Install test" means
`KitInstallerTest.realArchivesIfAvailable` installed the real archive through the app's
installer code (served from a local web server).

## Hi-hat openings per kit (audited 2026-12-19)

The Kits screen shows each store kit's hi-hat openings (`KitCatalog.Kit.withHatOpenings`), so kits with few can be dropped. The counts come from listing every hi-hat region of the installed program in sfizz f9336e5 by sample name: stick hits on the bow only, from tight or closed through to open. Pedal chicks, splashes, edge and shank hits are not counted.

| Kit | Openings | What they are and how they are reached |
|---|---|---|
| Big Rusty | 6 | tight on 42; closed, loose, quarter, half, open as CC4 zones on 46 |
| Swirly | 6 | tight on 42; closed, sizzling, quarter, half, open as CC4 zones on 46 |
| Unruly | 6 | tight on 42; closed, loose, quarter, half, open as CC4 zones on 46 |
| Virtuosity | 4 | closed on 42; half, three-quarter, open as CC4 zones on 46 |
| Naked Drums | 4 | tight on 42; closed, half, open as CC4 zones on 46 |
| Sam's Sonor | 3 | closed 42, half 56, open 46 (separate keys, no CC4) |
| SM Drums | 3 | tight 42, loose 44, open 46 (separate keys); the installer adds a crossfaded key 66 |
| Salamander | 9 | closed 42, seven semi-opens on 42 chosen by CC64, open 46. The app drives CC4, not CC64, so the semi-opens can't be reached from the pedal yet |
| MuldjordKit | 2 | closed, open |
| AVL Black Pearl, Red Zeppelin, Blonde Bop, Blonde Bop HR | 2 | closed 42, semi-open 46 |

## One program per kit, and note maps

The store lists one program per download (two for Unruly: sticks and brushes), the one
that fits a drum module best. Dropped: AVL Buskman's Holiday (a percussion set, not a
kit), DrumGizmo DRSKit (its stereo programs only play hi-hats on 46 and 26 with CC4, so
the closed note 42 the app sends is silent), Naked Drums' TD-12 map and every per-mic or
per-instrument program.

Every MIDI preset (Roland, Alesis, ATV, ...) translates its module's notes into one
internal layout: kick 36, snare 38, rim 40, cross-stick 37, toms 48/45/43/41, hi-hat
42 closed / 46 open / 44 pedal, crash 49 and 57, ride 51, bell 53. A store kit whose own
layout differs has a note map in the catalogue (`Kit.withNotes`, internal note -> kit
note). `MainActivity.pushMappingsToEngine` applies it after the preset, so it works for
every module, and pad taps and the mapping preview use it too. Imported kits have no map.

Checked by reading the sample file names each note plays in sfizz f9336e5 (2026-12-14):

| Kit | Map | Why |
|---|---|---|
| AVL (all four) | 48->45, 50->45, 43->41 | Two toms only: 45 rack, 41 floor (47 and 43 are their edges). 48 is a hi-hat swish. |
| Salamander | 37->41, 41->43, 47->45, 48->45, 50->45, 49->55, 51->52 | Own layout: 41 snare cross-stick, 45 hi tom, 43 lo tom, 47 cowbell, 55 crash 1, 52 ride 1, 49 is a ride bell. |
| Big Rusty | 48->47, 50->47, 47->45 | Four toms on 47/45/43/41 (14/15/18/22"); 48 is empty. 57 plays the china (only one crash). |
| Unruly | 48->47, 50->47, 47->45, 43->41 | Three toms: 47 (13"), 45 (14"), 41 (22"; 43 is its edge). |
| Swirly | 37->40, 53->51 | No cross-stick sample; 53 is a china and there is no ride bell. |
| Muldjord | 45->47, 43->45, 40->37 | Toms on 48/47/45/41; no rim on 40 (37 is the rimshot). 44 is a hi-hat choke with no sound. |
| Naked Drums (GM) | none | Already matches. |
| Sam's Sonor | 48->45, 50->45, 47->45, 41->43, 57->52 | Two toms (45, 43; 47 is stick clicks, 48 a snare). No second crash (52 is the crash tip). 37 is a snare hit; no cross-stick sample. |
| Virtuosity Drums | 45->48, 43->41, 47->50, 37->88 | Two toms: 48 high, 41 low (43 and 45 are its off-centre and rimshot). 47 is a tom cross-stick, so tom 2's rim plays the high tom's off-centre (50). 37 is a stick shot; the cross-stick is on 88. |
| SM Drums | 40->39, 45->47, 43->45, 41->43, 50->48, 44->50, 49->56, 51->62, 53->63 | Own layout: toms 48/47/45/43, 40 is a second snare (39 is the rimshot), 44 a loose hat (50 is the foot), 49 a foot-open hat, crashes 54-57, rides 60-63. |

The player can change these per kit by long-pressing a pad on Play (`KitSwaps`,
`SwapSheet`). A swap replaces the kit note of one app note (pad slot) on top of the
note map above, so it reaches everything the map does: MIDI pads, taps, loops, mixer
channels and the hi-hat split. Saved in prefs as `swap:<kit .sfz path>` = `49=54,51=60`;
removing a kit forgets them. The picker names sounds from each note's loudest
sample file (`NativeEngine.kitKeySamples`), dropping velocity and round-robin numbers.

Snare cross-stick (internal note 37), checked 2026-12-14 by sample names in sfizz or the
kit's keymap: AVL (all four) 37 side stick, Salamander 41 (mapped), Big Rusty 37
`sn_ss`, Unruly sticks and brushes 37 `s14_sstick`, Naked Drums 37 sidestick, SM Drums 37
sidestick, Virtuosity 88 (mapped). No cross-stick sample exists in Swirly (brush kit, 37
plays the rim 40), MuldjordKit (37 plays its rimshot) or Sam's Sonor (37 is a snare hit;
the kit has no rim samples either), so those three can't be fixed by a note map.

Hi-hat pedal (CC4): the app follows the e-kit convention, 127 = closed. Big Rusty and
Unruly e-kit programs and Naked Drums already do. Swirly's keymap ships with the
keyboard direction (127 = open), so the installer switches it to the e-kit block that
the file has commented out. Checked in sfizz: Swirly 46 rings about 2 s at CC4 0 and
0.3 s at 127. Salamander and AVL hats don't use CC4 (fixed closed and open samples).

Per-source quirks:

- **Karoryfer** ships e-kit versions of its programs in `Programs/ekit/`, but their
  `#include` paths only resolve from `Programs/` (loaded where they are, sfizz reports
  every include as missing and the kit is silent). The recipe copies them up as
  `Programs/*-ekit.sfz`.
- **Virtuosity Drums** ships its e-drum hi-hat as a keymap (`keymaps/hihat_on_pedal`:
  closed on 42, half / three-quarter / open on 46 by CC4) that no program uses, and for
  the keyboard direction. The recipe copies `02-full-kit.sfz`, points the copy at that
  keymap, flips the CC4 ranges (open 0-42, 3/4 43-84, half 85-127) and drops the mid,
  room, vintage and "epic" mic includes (off by default, but sfizz still preloads them:
  517 MB of RAM against 196 MB). It also changes `note_polyphony=0` to 16 above each
  mic's `hh_silences_map.sfz`: ARIA reads 0 as unlimited, sfizz clamps it to 1, so the
  choke "silence" region killed the closed hat started by the same hit and 42 was mute.
  Checked on the installed copy: 46 rings 7.9 s at CC4 0, 1.6 s at 127, 0.6 s for 42, and
  42 after an open hat chokes it within 0.9 s.
- **SM Drums** has no CC4 hi-hat: separate keys for tight (42), loose (44), open (46),
  foot (50), foot-open (49). The app's hi-hat split steps through three of them by
  pedal: tight (42) from CLOSED FROM up, loose (44) from half of CLOSED FROM, open (46)
  below that (`Kit.withHalfOpenHat(44)`; before 1.8.11 only 42 or 46, so there was no
  in-between sound). From 1.8.16 (recipe 3) the hi-hat splits instead play an e-kit key,
  66, that crossfades all three by CC4 (`Kit.withXfadeHat`, `KitCatalog.SM_XF_EDITS`):
  open below 24, open to loose 24-64, loose to tight 64-112, tight from 112, equal-power.
  The program includes copies of the three hat mapping files again after redefining
  their keys to 66, each under a `<master>` with its `xfin`/`xfout` CC4 range (sfizz
  skips an include path it has already read, hence the copies). The three layers share
  group 3, and sfizz doesn't let one key choke itself, so they don't cut each other, and
  the foot chick (50) and the original keys still choke them. The engine rescales CC4 so
  CLOSED FROM lands on 112 and fades the last hat on each new hat hit (0.15 s, or 0.05 s
  if the hat closed since). Checked with sfizz f9336e5 on the build machine with
  stand-in samples (sine at a different level per opening): CC4 0 and 24 play the open
  level only, 64 loose only, 112 and 127 tight only, between them both; 3 voices per hit,
  and with the hand-over a run of open hits stays at 6 voices. Not yet heard with the real
  samples. Swapping the hi-hat's open or closed sound goes back to the separate keys. Sample paths use
  backslashes, which sfizz handles. RAM after load: 312 MB. The authors' site gives no
  licence beyond "free"; Andy accepted that (2026-12-14) as long as the kit is credited,
  which the card does (authors plus a Source link to their page).
- Kits installed by an older build are brought up to date on the next app start
  (`KitInstaller.upgradeInstalled`, keyed on `RECIPE_VERSION`), without downloading again.

Not verified:

- The four GitHub snapshot downloads (`codeload.github.com`) could not be fetched from the
  build machine (its network proxy refuses that host), so their zip layout is inferred
  from the repos' file lists. If GitHub changes its snapshot layout, the install fails
  with a "doesn't contain the expected kit file(s)" message rather than installing a
  broken kit.
- Nothing has run on a phone yet: download speed, unpack time (the Salamander bzip2
  unpack took 53 s on the build machine; expect longer on a phone), and how much RAM the
  big kits need in sfizz on the Oppo.
- Background downloads (above) are checked by tests with Robolectric, not yet on a
  phone. If Android kills the app mid-download, the job is run again and resumes where
  it stopped (except GitHub snapshots).
- Note maps were checked from sample names and sfizz output, not by ear on a phone
  with a module plugged in.

## Adding a kit to the store

Follow these steps for every new kit, so it installs and plays correctly with no setup.

1. **Source and licence.** Use a stable direct URL: a release asset, an archive.org file,
   or a GitHub snapshot pinned to a commit, never a branch. Confirm the licence allows
   redistribution and note the author for the card.
2. **Size and checksum.** Download the file once. Record its exact byte size and SHA-256,
   and the unpacked size. A GitHub snapshot has no fixed checksum, so leave `sha256` null.
3. **Pick one program.** List every `.sfz` in the archive. Expose only the one meant for
   a drum kit: prefer an "e-kit" or GM program, stereo rather than per-mic, and the full
   kit rather than single drums. Expose two only for a real alternative (sticks and
   brushes). Skip a kit if it can't sound on 36, 38, 42/46/44, a tom and a cymbal.
4. **Check it loads where it is.** Load the chosen `.sfz` in the sfizz version the app
   pins (f9336e5, a Linux build is enough). If its `#include` paths only work from
   another folder (Karoryfer e-kits), add a `withCopies` step.
5. **Audit every pad slot.** For each internal note (kick 36, snare 38, rim 40,
   cross-stick 37, toms 48/45/43/41 and rims 50/47, hi-hat 42 closed / 46 open / 44 pedal,
   crash 49 and 57, ride 51, bell 53), list which sample files sfizz plays for that key,
   using region key ranges and sample file names. Don't trust "GM layout" claims: AVL
   puts a hi-hat swish on 48, and Salamander has its own layout.
6. **Write the note map.** For every slot that plays the wrong thing or nothing, add
   `{appNote, kitNote}` to `withNotes`. Spread missing toms over the nearest ones, and use
   another cymbal when there is no second crash. Never fix notes by editing kit files.
   The map is applied after the module preset, so it works for every module.
7. **Check the hi-hat pedal.** The app uses the e-kit direction: CC4 127 = closed. Play
   46 at CC4 0 and 127. It should ring for seconds when open and be short when closed.
   Sleep between render blocks, or sfizz's background loader cuts every tail at about
   170 ms. If the direction is backwards, add `withEdits` steps. Each find text must occur
   exactly once in the file, so start it with `\n` to avoid matching commented-out copies.
8. **Catalogue entry.** Add the `Kit` to `KitCatalog.KITS`: id, name, author, licence,
   one-line description, URL, format, strip-top-folder, sizes, SHA-256, entries and
   labels. Then copies, edits and notes as needed.
9. **Kits already installed.** If you change copies or edits for a kit people may have
   installed, bump `KitInstaller.RECIPE_VERSION`. A note map needs no bump, because it
   is read from the catalogue when the kit loads.
10. **Test.** Run the install test against the real file (below) with
    `KITSTORE_KEEP_DIR` set. Load the installed result in sfizz and repeat steps 5 and 7
    on it. Run all unit tests. Then add the kit and its map to the tables in this file.
11. **On the phone.** Install the kit from the store, hit every pad, and work the
    hi-hat pedal. Until then, say the kit is untested on a device.

## Adding a source

Add a `Kit` to `KitCatalog.KITS` with the URL, format, whether to strip a top folder,
exact size and SHA-256 when the file is static, and the `.sfz` files to list. Then run the
install test against the real file:

```sh
KITSTORE_REAL_DIR=/path/to/downloads gradle :app:testDebugUnitTest --tests '*KitInstallerTest*'
```

## Paid kits (Kits > Paid)

`PaidKitsPanel.java` lists paid kits that ship with an official SFZ file. The app only
opens the shop page: the licences allow personal use but forbid sharing the files, so
nothing is downloaded or hosted. After buying, unzip and add the folder from Kits > Import.

Checked 2026-12-14 on drum-drops.com: about 100 Drumdrops products, and only five mention
an SFZ patch, always in the **All Samples Pack** (£30), built on the separate-mic samples
and tested in Sforzando. Listed: Tony Allen Afrobeat, Vintage Funk, Memphis Soul, Vintage
Disco. Left out: 60s Motown (one rack tom, deliberate distortion). The product pages show
"sold out" images, but the Shopify product JSON shows every pack available.

None has been audited yet (note map, CC4 hi-hat direction, which program to use). Once a
kit is bought, run the "Adding a kit to the store" audit on the files and give it a note
map like a store kit.
