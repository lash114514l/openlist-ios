# Third-Party Notices — OpenList Android

This document lists third-party native and JVM libraries distributed with OpenList Android, their licenses, and corresponding source availability notices.

---

## `dev.jdtech.mpv:libmpv:1.0.0` (`libmpv-android`)

When OpenList Android is built with the default libmpv playback engine enabled (`-PenableMpvEngine=true`), it includes the `dev.jdtech.mpv:libmpv:1.0.0` Android Archive (AAR).

### Artifact & License Metadata

| Field | Value |
| --- | --- |
| **Maven Coordinate** | `dev.jdtech.mpv:libmpv:1.0.0` |
| **Repository** | Maven Central (`https://repo1.maven.org/maven2`) |
| **Artifact URL** | `https://repo1.maven.org/maven2/dev/jdtech/mpv/libmpv/1.0.0/libmpv-1.0.0.aar` |
| **AAR Size** | `47,574,467` bytes (`45.37 MiB`) |
| **AAR SHA-256** | `df146592480fc8418415a06b1f1a1d6318b0088e21f52254b0e9a82b61ca8fa2` |
| **Upstream Project** | `libmpv-android` (based on `mpv-android`) |
| **Author / Maintainer** | Jarne Demeulemeester (`jarnedemeulemeester`) |
| **Upstream Repository** | `https://github.com/jarnedemeulemeester/libmpv-android` |
| **Wrapper Source License** | MIT License (`Copyright (c) 2016 Ilya Zhuravlev`, `Copyright (c) 2016 sfan5 <sfan5@live.de>`) |
| **Effective Distributed Binary License** | **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)** (`https://www.gnu.org/licenses/gpl-3.0.txt`) |

> **Effective License Clarification:** Although the `1.0.0` POM metadata lists `MIT license` for the Kotlin/JNI wrapper, the bundled `FFmpeg` native libraries were compiled with `--enable-gpl --enable-version3` and linked by `libmpv.so`. Accordingly, as upstream explicitly confirmed in `libmpv-android` `v1.1.0`, the effective license of the distributed AAR binaries is **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)**.

### Bundled Component Versions & Licenses (`dev.jdtech.mpv:libmpv:1.0.0`)

| Component | Version in `1.0.0` | Linkage | License |
| --- | --- | --- | --- |
| `libmpv-android` wrapper (`libplayer.so`, `MPVLib.kt`) | `1.0.0` | Shared / JAR | MIT |
| `mpv` (`libmpv.so`) | `0.41.0` | Shared | GPL-2.0-or-later |
| `FFmpeg` (`libav*.so`, `libsw*.so`) | `8.1` | Shared | GPL-3.0-or-later (`--enable-gpl --enable-version3`) |
| `libplacebo` | `7.360.1` | Static (in `libmpv.so`) | LGPL-2.1-or-later |
| `libass` | `0.17.4` | Static (in `libmpv.so`) | ISC |
| `Lua` | `5.2.4` | Static (in `libmpv.so`) | MIT |
| `mbedTLS` | `3.6.6` | Static (in `libavformat.so`) | Apache-2.0 |
| `FreeType` | `2.14.3` | Static (in `libmpv.so`) | FreeType License (FTL) or GPL-2.0-or-later |
| `fontconfig` | `2.17.1` | Static (in `libmpv.so`) | Fontconfig License (permissive) |
| `FriBidi` | `1.0.16` | Static (in `libmpv.so`) | LGPL-2.1-or-later |
| `HarfBuzz` | `14.1.0` | Static (in `libmpv.so`) | Old MIT |
| `libunibreak` | `6.1` | Static (in `libmpv.so`) | Zlib |
| `dav1d` | `1.5.3` | Static (in `libavcodec.so`) | BSD-2-Clause |
| `libxml2` | `2.15.2` | Static (in `libavformat.so` / `libmpv.so`) | MIT |
| Android NDK C++ STL (`libc++_shared.so`) | NDK `29.0.14206865` | Shared | Apache-2.0 with LLVM Exception |

### Corresponding Source Availability Notice (GPL-3.0-or-later)

In compliance with the GNU General Public License v3.0 or later (`GPL-3.0-or-later`):

1. **OpenList Android Application Source Code:** Complete corresponding source code for OpenList Android is publicly available at `https://github.com/lash114514l/openlist-ios` (Android branch and release tags `android-v*`).
2. **Upstream `libmpv-android` Build Scripts & Native Dependency Sources (`v1.0.0`):** Complete build scripts, dependency version pins (`buildscripts/include/depinfo.sh`), JNI C++/Kotlin wrapper source, and upstream build recipes corresponding to `dev.jdtech.mpv:libmpv:1.0.0` are publicly available at `https://github.com/jarnedemeulemeester/libmpv-android` (tag `v1.0.0`).
3. **Optional Compile-Time Exclusion:** Builds that omit `dev.jdtech.mpv:libmpv` entirely can be produced using `-PenableMpvEngine=false`, which excludes the AAR dependency and native `libmpv` binaries from the compiled APK.
