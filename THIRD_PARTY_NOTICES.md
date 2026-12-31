# Third-Party Notices & Clean-Room License Compliance

This repository (**ColorOS17HomeToolkit**) is licensed under the **GNU General Public License v3.0 (GPL-3.0)** (see [LICENSE](LICENSE)).

This document records upstream open-source references, compatible-license notices, and explicit clean-room implementation boundaries followed during the `v1.9.0-c17.6.4` gesture/spring architecture work.

---

## 1. Compatible Licenses (GPL-3.0 / MIT / Apache-2.0)

No verbatim vendor source dumps are vendored into this repository; where concepts, formulas, or architectural patterns were consulted or adapted under compatible terms, the original projects and their licenses are listed below:

### GPL-3.0 (compatible with GPL-3.0)
- **Mangi-11/Eta** — event-driven `system_server` accessibility keep-alive with backoff/cooldown and `recent_style_switcher` design concept. Licensed under GNU GPL v3.0.
- **Kostubet/OFlow** — gesture flow & spring motion reference. Licensed under GNU GPL v3.0.
- **RakhaShi-0/ColorOS-FoldMotion** — ColorOS motion/spring reference. Licensed under GNU GPL v3.0.
- **OrvexOS/iOneUi** — gesture and launcher animation reference. Licensed under GNU GPL v3.0.
- **thetvplus/customiuizer-a14** — Android 14+ launcher hook structure reference. Licensed under GNU GPL v3.0.

### MIT (one-way compatible with GPL-3.0)
- **xieincz/Home_Visibility_Fix** — inspiration for return-to-home surface visibility (`setShow`), configuration recreation retention, Home/gesture animation fixes, and minimal settings design. Licensed under the MIT License.
- **jtrivedi/Wave** — spring animation parameter/curve reference. Licensed under the MIT License.
- **zhangnew/OplusShortcutNoAnim** — Oplus transition/shortcut animation reference. Licensed under the MIT License.

> Standard MIT License notice (applicable to any MIT-referenced ideas/portions):
> Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files, to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, subject to the inclusion of the copyright notice and permission notice. THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND.

### Apache-2.0 (one-way compatible with GPL-3.0)
- **olilio3/HyperSpring** — spring dynamics modeling reference. Licensed under the Apache License, Version 2.0.
- **PoweredBySaintDiana/PixelMotionSuite** — motion interpolation reference. Licensed under the Apache License, Version 2.0.
- **AOSP Launcher3 / WMShell** (`TransitionInfo`, `RemoteTransition`, `OverScroller`, Shell Transitions `mergeAnimation` protocol semantics). Licensed under the Apache License, Version 2.0.

> Standard Apache-2.0 notice:
> You may obtain a copy of the License at `https://www.apache.org/licenses/LICENSE-2.0`. Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.

---

## 2. Clean-Room Boundary — AGPL-3.0 & Unlicensed / Proprietary Projects

To strictly protect this repository's GPL-3.0 license integrity and respect upstream authors' rights, **zero source code was copied, pasted, decompiled into our tree, or line-by-line translated** from any of the following projects. All physics equations (`ClosedFormSpring`, `Ios27SpringSpec`), state machines (`TransitionDirectorPolicy`, `InterruptHandoverPolicy`), launch-bridge admission/TTL logic (`LaunchBridgePolicy`), and runtime hooks (`GestureDirectorBridge`, `FullGestureTuningHook`, `PrivilegedLaunchRunner`, `InterruptHandoverAdapter`, `NiagaraLaunchBridgeHook`) are **independently designed and written from scratch in pure Java** based on standard damped harmonic oscillator math, public Android/WMShell APIs, and local bytecode analysis of the target device's own `OplusLauncher 17.6.4`.

### AGPL-3.0 (high-level concept awareness only; zero source copied)
- **ColdP/HyperChanger**
- **suqi8/OShin**
- **ReChronoRain/HyperCeiler**

### No Open-Source License / All Rights Reserved (strict clean-room; zero source copied or translated)
- **kev1nweng/NothingKit**
- **drake-lol/HyperLauncher**
- **ecxjt1145/LauncherAnimTuner**
- **thetvplus/ios-core-lib**
- **Mubai-meng/FKColorOS**

---

## 3. Additional Acknowledgements
- **jiemo9527/A11yKeeper** — force-stop observation recovery and jitter suppression reference.
- **Kepsilent/noclearbtn-module** — type-signature lookup pattern (avoiding hardcoded obfuscated names where feasible).
- **Tacrine/cos-gesture** — Root-to-Shizuku dual-channel privileged execution pattern.
