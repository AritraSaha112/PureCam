# PureCam

<img src="logo.png" width="120" alt="PureCam logo">

An open-source camera for Android, built and tuned for the **Samsung Galaxy S21 FE**. It can shoot natural, unprocessed photos, or use processed looks, Portrait blur and 4K video (Standard, Natural or LOG).

## Modes

Swipe the viewfinder sideways or tap the mode names: **Night · Video · Photo · Portrait · Pro**

### Photo, Portrait and Pro: looks (palette button)
| Look | What it does |
|---|---|
| **Natural** | Phone processing **off**: no phone noise reduction, sharpening, local tone-mapping or distortion correction. Plain sRGB curve. Grain is removed by merging frames (see below), then PureCam sharpens lightly. |
| Standard | The phone's tone curve, cleaner and with light sharpening |
| Vivid / Rich contrast / Warm / Cool / Film / Mono | Standard processing plus a colour grade, shown **live** in the viewfinder and applied to the saved JPEG |

Optional RAW (DNG) keeps the untouched sensor data.

### How a photo is made
On by default (Settings › Clean photos). Hold still while the ring round the shutter fills; the rest continues in the background, with zoom, focus and modes usable.

1. **Burst.** 6 to 8 normal frames (up to 15 in Night), then two frames three stops darker.
2. **Merge.** Frames are aligned tile by tile and averaged, which cuts random grain by up to √N without smearing detail. Areas that moved use a single frame, so there are no ghosts.
3. **HDR.** Where the picture is burnt out, the darker frames supply the detail, and local tone mapping fits it on the screen. If nothing is burnt out, HDR changes nothing. Phones brighten such frames by themselves, unevenly, and lamps pulse with the mains, so the brightness is matched block by block. Frames that show something else are left out. Needs a lens with manual exposure; can be switched off. Not used in Pro.
4. **Finish on the graphics chip.** Clean-up, light sharpening, tone and colour run in OpenGL ES 3 shaders. If the driver fails or draws nonsense, the processor does the same arithmetic instead.

**Digital zoom** is done by PureCam: it reads the whole sensor, merges only the zoomed part at the sensor's own size (4 frames more from 2×) and enlarges the finished picture up to 3×. Letting the phone enlarge each frame first turns noise into blotches.

Flash photos use one frame. RAW files saved alongside (Settings) are always one untouched frame, taken as a shot of its own, so the JPEG is the same with RAW on or off.

3.0.0 also merged RAW frames into the JPEG. That is switched off (`MERGE_RAW` in `CameraEngine.kt`): the S21 FE doesn't supply usable colour data with its RAW frames, and photos came out washed out with dark corners.

### Night
Exposures of up to about 1/8 s (longer only when it is very dark), as long as a hand can hold, and up to 15 of them. In Photo, PureCam offers Night when the scene is dim.

**Focus and brightness:** tap the picture to focus, then drag up or down (along the sun slider) to make it brighter or darker, also in video. Tap somewhere else to start again at normal brightness.

### Portrait
Person-aware background blur (ML Kit selfie segmentation, runs on the phone). The aperture control (ƒ1.4 to ƒ16) sets the blur strength. Works on every lens, and the 3× telephoto gives the most flattering compression. The blur is computed after you take the photo.

### Video
- **4K or 1080p, 30 or 60 fps** (60 fps when the phone offers it to apps), H.264 or HEVC, 48 kHz stereo AAC audio.
- **Standard**: stabilised, clean, Rec.709. Upload straight to YouTube (4K30 ≈ 50 Mbps H.264).
- **Natural**: processing and stabilisation crop off.
- **HDR 10-bit**: HLG in HEVC, on phones that offer 10-bit recording to apps (Android 13 or later). Otherwise it is greyed out.
- **PureLog**: a flat log curve through the camera's tone-map, which keeps highlight and shadow detail for grading. Apply `luts/PureLog_to_Rec709.cube` in DaVinci Resolve, Premiere or CapCut, then grade.
- **All lenses with smooth, animated zooms between them, even while recording.** Video uses the phone's multi-camera zoom system, so the phone hands over between the 0.5×, 1× and 3× modules.

## Astro

For the phone on a tripod under a dark sky.

- **Tonight's sky** lists what can be recorded from where you are: 371 nebulae, galaxies and star clusters from [OpenNGC](https://github.com/mattiaverga/OpenNGC) (CC BY-SA 4.0), with height, direction and best time, darkness and Moon. Positions are computed on the phone and refresh every 30 seconds. The rating compares each object's light with the glow of the sky for this lens; it is an estimate and knows nothing about clouds. The position you give it is stored on the phone and not sent anywhere. (The app does have internet permission: Google's ML Kit, used for Portrait, brings it along. PureCam's own code makes no connections.)
- **Finder**: pick a target and the viewfinder shows which way to turn. Compasses in phones are often off by 5 to 10 degrees.
- **Runs** of 5 to 1000 RAW frames up to 30 s: lights, darks, bias and flats, in `DCIM/PureCam/Astro/<date>_<target>/`, ready for Siril or DeepSkyStacker.
- **Stacking on the phone** in batches of 10, while the next ones are exposed. Ten frames together show what one can't: how the lens darkens towards the corners in each colour, the sky's glow, and warm pixels. All three are taken out. The best frame of the first batch sets the scale, stars are matched (the sky turns, lenses bend lines, tripods get bumped), satellites and cloudy or blurred frames are left out, and a stretch shows the faint light.
- **Test** takes one frame and shows the star width, for focusing.

Samsung tells apps that only short exposures are possible. PureCam asks for the long one anyway and reports what the sensor really did.

## Zoom
- **Buttons .5 · 1 · 2 · 3** (as far as your lenses go). The lit one shows the live value, e.g. 2.4×. 1×, 2× and 3× on the main camera switch without reopening it.
- **Zoom dial:** drag sideways on the buttons, long-press one, or pinch the viewfinder. One logarithmic dial runs across all lenses up to 10×.
- While recording, only zoom levels reachable on the current camera are offered.
- Zoom uses the sensor crop, which every Android camera supports. If a phone ignores it, PureCam detects that and zooms the viewfinder and saved photo itself.

## Lenses (including the 3× telephoto)
**Galaxy S21 FE:** Samsung only exposes the ultra-wide (ID 2), the main (ID 0) and the front cameras to apps. The telephoto isn't listed as its own camera. PureCam 2.1 therefore asks the main camera for 3× zoom. At about 3× and above, unless the camera reports that the telephoto took over, a small **"3× telephoto"** button appears above the zoom buttons. Tapping it opens Samsung's camera (the only app Samsung lets use the telephoto) for that shot, and the photo or video is saved straight into DCIM/PureCam. Settings › Camera diagnostics produces a full report of what your phone exposes.

PureCam probes every camera ID, including the ones Samsung hides from the public list. If the telephoto (or ultra-wide) can't be opened directly, PureCam reaches it through the phone's **multi-camera zoom system** (`CONTROL_ZOOM_RATIO` = 3.0), where the phone switches to the real telephoto module itself. Settings › Camera diagnostics shows exactly what was detected, which route is used and which sensor is active.

## Get the APK
Push this folder to GitHub. GitHub Actions builds `PureCam.apk` and publishes it under **Releases › Latest build**.

## Design
Each mode has its own hue. All of them have the same lightness in the OKLCH colour space, so they read equally well and none dominates. Whatever touches the picture is neutral, because a tint beside a photo changes how its colours look. Red only ever means recording.

## Licence
Apache-2.0. The Figtree typeface is under the SIL Open Font License (`licences/Figtree-OFL.txt`).
