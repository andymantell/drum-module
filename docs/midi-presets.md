# Module MIDI presets: sources

Each built-in preset (`MidiPresets.java`) translates a drum module's factory-default
MIDI notes to the General MIDI drum notes most SFZ kits use. Module notes come only
from the manufacturer's own documentation. Modules without a published map are left
out; use **Learn my module** in the app for those.

| Preset | Source |
|---|---|
| ATV xD3 (unconfirmed) | No ATV MIDI documentation. Notes are the `noteNum` values in xD3 kit files (a kit exported from Andy's module, and ATV's add-on kits), per andymantell/ATV-EXS-5-kit-spec SPEC.md §6.1: kick 36; snare 38/40/37; toms 48, 45, 43; hi-hat bow 46, edge 26, foot 44; crash 49/55; ride 51/59/53; crash 2 57/52. Not yet confirmed that MIDI out sends the same notes, or which CC the pedal sends. |
| Roland TD-07 | Roland support, "TD-07: Default MIDI Note Map" https://support.roland.com/hc/en-us/articles/24553430488091 |
| Roland TD-17 | Roland support, "TD-17KV2: Default MIDI Note Map" https://support.roland.com/hc/en-us/articles/39437297510683 |
| Roland TD-25 | Roland support, "TD-25: Default MIDI Note Number Map" https://support.roland.com/hc/en-us/articles/115000201706 (no closed-edge note listed) |
| Roland TD-27 | Roland support, "TD-27: Default MIDI Note Map" https://support.roland.com/hc/en-us/articles/4407474950811 |
| Roland V71 | Roland support, "V71: Default MIDI Note Map" https://support.roland.com/hc/en-us/articles/34415345433627 |
| Alesis Nitro / Nitro Max / Nitro Ultimate | Nitro Drum Module User Guide v1.2 (alesis.com), Nitro Ultimate Drum Module User Guide v1.1 §5.2 (cdn.inmusicbrands.com), Nitro Max Kit User Guide §5.2 |
| Alesis Nitro Ultimate XL | Nitro Ultimate XL Drum Module User Guide v1.0 §5.2 https://cdn.inmusicbrands.com/alesis/nitro-ultimate-xl/Nitro_Ultimate_XL_Drum_Module_-_User_Guide_-_v1.0.pdf |
| Alesis DM7X | DM7X Module User Guide rev B, Appendix https://www.alesis.com/rscdn/912/documents/dm7x_module___user_guide___revb.pdf |
| Alesis Command | Command Drum Module User Guide v1.4M, "Default Trigger MIDI Note Assignments" https://www.alesis.com/rscdn/1867/documents/Command%20Drum%20Module%20-%20User%20Guide%20-%20v1.4M.pdf |
| Alesis Crimson III | Crimson III Drum Module User Guide v1.0 §4.2.2 https://cdn.inmusicbrands.com/alesis/crimsonIII/CRIMSON%20III%20%20Drum%20Module%20-%20User%20Guide%20-%20v1.0.pdf |
| Millenium MPS-1000 | Thomann MPS-1000 User Manual §11.4 p.44 https://images.static-thomann.de/pics/atg/atgdata/document/manual/c_511732_528678_v2_r4_en_online.pdf |
| Simmons SD500 | SD500 Owner's Manual p.26 https://simmonsdrums.net/wp-content/uploads/2022/09/Simmons-SD500-Manual.pdf |
| Simmons SD1200 / SD1250 | SD1200 and SD1250 Owner's Manuals, Appendix https://simmonsdrums.net/wp-content/uploads/2022/09/Simmons-SD1200-Manual-1.pdf , https://simmonsdrums.net/wp-content/uploads/2022/09/Simmons-SD1250-Manual.pdf |
| Simmons Titan 50 | Titan 50 Owner's Manual p.28 https://simmonsdrums.net/wp-content/uploads/2022/09/Simmons-Titan-50-Manual.pdf |
| Simmons Titan 70 | Titan 70 Owner's Manual p.28 https://simmonsdrums.net/wp-content/uploads/2023/12/Simmons-Titan-70-Manual.pdf |
| EFNOTE 3 / 5 / 7 | EFNOTE 3/5/7 User Guide, "About the MIDI messages" p.12 https://fullcompass.com/common/files/86060-EFNOTE357UserGuide.pdf |
| Yamaha DTX402 / 432 / 452 | DTX402K/432K/452K MIDI Reference p.1 https://usa.yamaha.com/files/download/other_assets/8/1181128/dtx402k_432k_452k_en_rm_a0.pdf |

## Not included, and why

- **ATV xD3 (EXS-1 Mk2/2 Mk2/3/3CY/5)**: included above only as "unconfirmed". ATV publishes no MIDI note list. Checked the EXS-5,
  EXS-3, EXS-3CY and EXS-1/2 Mk2 user's manuals (EN, JA, KO), the xD3 firmware 1.3 and 1.42
  release notes, and ATV's Japanese support page. The manuals only give MIDI channel settings.
- **ATV aD5**: the aD5 Reference Guide says note numbers are user-set per zone but lists no defaults.
- **Roland TD-02**: Roland's note-map article needs a Roland Backstage login.
- **Yamaha DTX-PRO / DTX6 / DTX8**: the DTX-PRO Data List v2.00 has no default note table.
- **Roland TD-9, TD-11, TD-15**: their owner's manuals explain how to change notes but give no default table.
- **Simmons SD2000, SD5K, SD9K, Titan 20, Titan 90**: the manual links on simmonsdrums.net returned stub pages, not PDFs.
- **Yamaha DTX700, Millenium MPS-850**: notes are set per kit or the manual has no default table.
- **Alesis Strike**: the module guide lists no default notes (it does document the
  "HiHat: Note+CC#4" option).

## Mapping policy

- Zones that already are a GM drum note keep it (36, 38, 40 rim shot, 37 cross-stick,
  toms, 42/44/46, 49/57, 51, 53).
- Tom rims play the tom's head note (GM has no tom rims; 39/47/50/58 are other GM sounds).
- Cymbal edges and cups play the cymbal's bow note; hi-hat edges play the open/closed bow note.
- Sounds with no GM equivalent are marked "our choice" in the app: hi-hat half-open and
  foot splash play Open Hi-Hat (46); EFNOTE crash 3 plays Crash 2 (57).
- Hi-hat pedal: CC4, 0 = open, 127 = closed, passed straight to the kit.

## Learn my module

The wizard records the hi-hat pedal CC (and its direction), then the note each zone
actually sends. If the module sends the same note for open and closed hi-hat, the
engine picks Open (46) or Closed (42) Hi-Hat from the pedal position (closed from
CC4 64 by default; move it in Setup > Hi-hat pedal). A pedal CC other than 4, or one running closed-to-open, is remapped to CC4
running open-to-closed.
