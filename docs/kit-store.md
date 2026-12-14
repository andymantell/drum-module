# Kit store

Kits > Store lists free SFZ drum kits the app can download and install by itself.
The catalogue is `app/src/main/java/dev/drummodule/proto/KitCatalog.java`. The
installer (download, resume, checksum, unpack, manifest) is `KitInstaller.java`, and the
screen is `KitStorePanel.java`.

## How an install works

1. Download to `kits/.store/<id>.part`. If the download stops (network drop, Cancel),
   tapping the button again resumes it with an HTTP Range request. GitHub snapshot zips
   (below) are generated on the fly, so they can't be resumed and restart from zero.
2. If the catalogue has a SHA-256 for the file, check it. A mismatch deletes the file.
3. Unpack into `kits/.store/<id>.unpack/`: zip with Android's built-in `ZipFile`,
   `.tar.bz2` with Apache Commons Compress. Optionally strip one top-level folder.
   Paths that would escape the folder are refused.
4. Run the source's extra steps (for Karoryfer: copy the e-kit programs, see below).
5. Check every listed kit `.sfz` exists, write a `.kitstore` manifest, rename the folder
   to `kits/store-<id>/`, delete the download.

The Installed list shows only the `.sfz` files named in a store kit's manifest, with
friendly names. Big kits ship hundreds of helper `.sfz` files (mappings, keymaps) that are
not meant to be loaded on their own. Kits imported by hand are listed as before.

Before starting, the app checks free space (download + unpacked size + 200 MB) and asks
before downloading more than 50 MB on a metered connection.

## Catalogue (checked 2026-12-14)

| Kit | Source and recipe | Licence | Download | Checked |
|---|---|---|---|---|
| AVL Black Pearl, Red Zeppelin, Blonde Bop, Blonde Bop HR, Buskman's Holiday | bandshed.net `AVLDrumkits_SFZ/*.zip`, one folder inside | CC BY-SA 3.0 (bandshed.net/avldrumkits) | 14 to 22 MB each | SHA-256, install test, sfizz load |
| Salamander Drumkit | archive.org `SalamanderDrumkit/salamanderDrumkit.tar.bz2`, files at the root | CC BY-SA 3.0 (archive.org metadata) | 370 MB, 479 MB unpacked | SHA-256, install test, sfizz load |
| Big Rusty Drums | GitHub release zip, sfzinstruments/karoryfer.big-rusty-drums v1.100 | CC0 1.0 (LICENSE in the zip) | 591 MB, 697 MB unpacked | SHA-256, install test, sfizz load |
| Swirly Drums | GitHub release zip, karoryfer.swirly-drums v1.104 | CC0 1.0 | 828 MB, 1.7 GB unpacked | SHA-256, install test, sfizz load |
| Unruly Drums | GitHub release zip, karoryfer.unruly-drums v1.100 | CC0 1.0 | 645 MB, 777 MB unpacked | SHA-256, install test, sfizz load |
| DrumGizmo MuldjordKit | snapshot zip of sfzinstruments/DrumGizmo.MuldjordKit at fc16571 | CC BY 4.0 | about 340 MB | sfizz load (from a git clone) |
| DrumGizmo DRSKit | snapshot zip of sfzinstruments/DrumGizmo.DRSKit at b014489 | CC BY 4.0 | about 733 MB | sfizz load (from a git clone) |
| Naked Drums | snapshot zip of sfzinstruments/WilkinsonAudio.NakedDrums at 407732a | CC BY 4.0 | about 1.2 GB | sfizz load (from a git clone) |
| Sam's Sonor | snapshot zip of sfzinstruments/SamsSonor at ef3e320 | CC BY-SA 4.0 | about 36 MB | sfizz load (from a git clone) |

"sfizz load" means the kit's listed `.sfz` files were loaded with the same sfizz commit
the app uses (f9336e5), built for Linux: every file loaded with no parse errors, had
regions, and produced sound when notes 35 to 59 were played. "Install test" means
`KitInstallerTest.realArchivesIfAvailable` installed the real archive through the app's
installer code (served from a local web server).

Per-source quirks found while checking:

- **Karoryfer** ships e-kit versions of its programs in `Programs/ekit/`, but their
  `#include` paths only resolve from `Programs/` (loaded where they are, sfizz reports
  every include as missing and the kit is silent). The recipe copies them up as
  `Programs/*-ekit.sfz`. The e-kit versions read hi-hat openness from CC4 with the e-kit
  polarity; the plain versions use the keyboard polarity.
- **Multi-mic sfzinstruments kits** (Muldjord, DRSKit, Naked Drums) have one `.sfz` per mic
  in `Multi*` folders for ARIA's multi-output mode. The store lists only the stereo
  programs (and Naked Drums' GM and Roland TD-12 maps).
- **DRSKit** N and W: the repo's `.ariax` files pair `Multi-N` with "no whiskers" and
  `Multi-W` with "whiskers only".

Not verified:

- The four GitHub snapshot downloads (`codeload.github.com`) could not be fetched from the
  build machine (its network proxy refuses that host), so their zip layout is inferred
  from the repos' file lists. If GitHub changes its snapshot layout, the install fails
  with a "doesn't contain the expected kit file(s)" message rather than installing a
  broken kit.
- Nothing has run on a phone yet: download speed, unpack time (the Salamander bzip2
  unpack took 53 s on the build machine; expect longer on a phone), and how much RAM the
  big kits need in sfizz on the Oppo.
- Downloads run inside the app. If Android kills the app mid-download, resume picks up
  where it stopped (except GitHub snapshots).
- Note maps: AVL kits use the GM layout (35 to 62). The others are not checked against
  the xD3; use Setup > Pad mapping.

## Adding a source

Add a `Kit` to `KitCatalog.KITS` with the URL, format, whether to strip a top folder,
exact size and SHA-256 when the file is static, and the `.sfz` files to list. Then run the
install test against the real file:

```sh
KITSTORE_REAL_DIR=/path/to/downloads gradle :app:testDebugUnitTest --tests '*KitInstallerTest*'
```
