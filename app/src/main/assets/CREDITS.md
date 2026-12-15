# Credits

## LUTs

Every LUT has 33 points per side. Input and output are display-referred sRGB. The film names below say
what each film LUT is based on. Kasumi is not connected to or approved by any film maker.

### Original grades

Made for Kasumi by `tools/build_luts.py`, with no outside source:

Kasumi, Sea Glass, Blue Hour, Powder, Third Signal, Red Tide, Violet Shift, Cicada, Last Train, Bone,
Clay, Ash, Salt Flat

### Sera set

Made for Kasumi by `tools/build_luts.py` from the written recipes in `serafin-modes-and-luts.md`, with no
outside LUT. The thumbnails use a test image that the same script draws:

Sera Cobalt, Sera Mono Crush, Sera Neon Noir, Sera Chungking, Sera Olive Dark

### spektrafilm

| LUT | Based on | Download |
|---|---|---|
| Portrait 400 | Kodak Portra 400 on Portra Endura paper | https://huggingface.co/Norton0924/OpenSourceLuts/resolve/484c3c1fdc612082915e5876cd0450eb8a0d2431/luts/pro/olut_P09_sk.lut16 |
| Gold 200 | Kodak Gold 200 on Portra Endura paper | https://huggingface.co/Norton0924/OpenSourceLuts/resolve/484c3c1fdc612082915e5876cd0450eb8a0d2431/luts/daily/olut_D17_sk.lut16 |
| Cine 500T | Kodak Vision3 500T on 2383 print film | https://huggingface.co/Norton0924/OpenSourceLuts/resolve/484c3c1fdc612082915e5876cd0450eb8a0d2431/luts/cine/olut_C13_sk.lut16 |
| Vivid 100 | Kodak Ektar 100 on Portra Endura paper | https://huggingface.co/Norton0924/OpenSourceLuts/resolve/484c3c1fdc612082915e5876cd0450eb8a0d2431/luts/pro/olut_P05_sk.lut16 |

- Derived from spektrafilm by Andrea Volpato: https://github.com/andreavolpato/spektrafilm
- Licensed CC BY-SA 4.0: https://creativecommons.org/licenses/by-sa/4.0/
  (full text in `licenses/spektrafilm-CC-BY-SA-4.0.txt`). The four modified LUTs have the same licence.
- Modified by NicePhoto (see `licenses/NicePhoto-CHANGELOG.txt`).
- Modified for Kasumi: highlights and blacks lifted, converted to `.cube`.

### t3mujinpack

| LUT | Based on | Download |
|---|---|---|
| Chrome 64 | Kodak Kodachrome 64 | https://raw.githubusercontent.com/t3mujinpack/t3mujinpack/0b421f3e25209ed78253d1724a29cc6255c5e7fe/haldcluts/t3mujinpack%20-%20Color%20Slide%20-%20Kodak%20Kodakchrome%2064.png |

- Project: https://github.com/t3mujinpack/t3mujinpack
- Copyright (c) 2017 João Almeida. MIT License (full text in `licenses/t3mujinpack-MIT.txt`).
- Modified for Kasumi: smoothed, resampled from 144 to 33 points per side, blacks lifted, converted to
  `.cube`.

`tools/build_luts.py` checks the SHA-256 of every download before it converts the file.

### LUT ARCHIVE

The 64 LUTs in `luts/archive` and their `looks.json`, unchanged from
https://lut.openanthropic.com/download/lut-archive-64-luts.zip (downloaded 2026-12-06, SHA-256
A50FF8A30DD80EADADD0AAC1331B532D19F54148A344E50CAFE2DD41EEE7B76A). They are original recipes that
approximate the named films and cameras, with no film scans and no camera maker's LUT data. Their
thumbnails use the test image that `tools/build_luts.py` draws.

- Project: https://github.com/shisongsong/lut-studio
- Licence:

```
MIT License

Copyright (c) 2026 shisongsong

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Font

Geist Mono: https://github.com/google/fonts/tree/main/ofl/geistmono

SIL Open Font License 1.1 (full text in `licenses/GeistMono-OFL.txt`).
