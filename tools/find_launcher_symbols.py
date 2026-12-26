#!/usr/bin/env python3
"""Offline R8 symbol resolver for OplusLauncher -> LauncherSymbols.java.

Replaces manual decompilation across ColorOS OTAs without bundling DexKit/Kotlin/native
libraries into the APK. Anchors on stable un-obfuscated class names, inheritance chains,
field/method descriptors, log strings, and bytecode references.

Usage:
  python tools/find_launcher_symbols.py --apk path/to/OplusLauncher.apk
  python tools/find_launcher_symbols.py --apk path/to/OplusLauncher.apk --verify path/to/LauncherSymbols.java --version 17.6.4
  python tools/find_launcher_symbols.py --apk path/to/OplusLauncher.apk --json out.json
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
import time
import zipfile
from collections import defaultdict
from dataclasses import dataclass, field
from typing import Dict, Iterable, List, Optional, Sequence, Set, Tuple

try:
    from loguru import logger
    logger.remove()
except ImportError:
    pass

from androguard.core.dex import DEX


def to_desc(name: str) -> str:
    if name.startswith("L") and name.endswith(";"):
        return name
    return "L" + name.replace(".", "/") + ";"


def to_java(desc: str) -> str:
    if desc.startswith("L") and desc.endswith(";"):
        return desc[1:-1].replace("/", ".")
    return desc


def is_array_of(desc: str) -> Optional[str]:
    if desc.startswith("[L") and desc.endswith(";"):
        return desc[1:]
    return None


@dataclass
class MethodInfo:
    cls: str
    name: str
    desc: str
    access: str
    obj: object
    _strings: Optional[List[str]] = None
    _field_refs: Optional[List[Tuple[str, str]]] = None
    _call_refs: Optional[List[Tuple[str, str]]] = None

    def _scan(self) -> None:
        if self._strings is not None:
            return
        strs: List[str] = []
        frefs: List[Tuple[str, str]] = []
        crefs: List[Tuple[str, str]] = []
        code = self.obj.get_code()
        if code:
            for ins in code.get_bc().get_instructions():
                op = ins.get_name()
                out = ins.get_output()
                if op.startswith("const-string"):
                    parts = out.split(", ", 1)
                    if len(parts) == 2:
                        s = parts[1].strip()
                        if len(s) >= 2 and s[0] == s[-1] and s[0] in ("'", '"'):
                            s = s[1:-1]
                        strs.append(s)
                elif op.startswith(("iget", "iput", "sget", "sput")):
                    tok = out.split(", ")[-1].strip()
                    frefs.append((op, tok))
                elif op.startswith("invoke-"):
                    tok = out.split(", ")[-1].strip()
                    crefs.append((op, tok))
        self._strings = strs
        self._field_refs = frefs
        self._call_refs = crefs

    @property
    def strings(self) -> List[str]:
        self._scan()
        return self._strings  # type: ignore[return-value]

    @property
    def field_refs(self) -> List[Tuple[str, str]]:
        self._scan()
        return self._field_refs  # type: ignore[return-value]

    @property
    def call_refs(self) -> List[Tuple[str, str]]:
        self._scan()
        return self._call_refs  # type: ignore[return-value]

    @property
    def is_static(self) -> bool:
        return "static" in self.access


@dataclass
class FieldInfo:
    cls: str
    name: str
    desc: str
    access: str

    @property
    def is_static(self) -> bool:
        return "static" in self.access


@dataclass
class ClassInfo:
    desc: str
    super_desc: str
    ifaces: List[str]
    fields: List[FieldInfo]
    methods: List[MethodInfo]

    @property
    def java(self) -> str:
        return to_java(self.desc)

    def fields_by_desc(self, desc: str, static: Optional[bool] = None) -> List[FieldInfo]:
        out = [f for f in self.fields if f.desc == desc]
        if static is not None:
            out = [f for f in out if f.is_static == static]
        return out

    def field(self, name: str) -> Optional[FieldInfo]:
        for f in self.fields:
            if f.name == name:
                return f
        return None

    def methods_by_desc(self, desc: str, static: Optional[bool] = None) -> List[MethodInfo]:
        out = [m for m in self.methods if m.desc == desc]
        if static is not None:
            out = [m for m in out if m.is_static == static]
        return out

    def methods_named(self, name: str) -> List[MethodInfo]:
        return [m for m in self.methods if m.name == name]

    def methods_containing(self, needle: str) -> List[MethodInfo]:
        return [m for m in self.methods if any(needle in s for s in m.strings)]


class DexIndex:
    def __init__(self, apk: Optional[str], dex_dir: Optional[str]) -> None:
        t0 = time.time()
        raw_dexs: List[Tuple[str, bytes]] = []
        if apk:
            with zipfile.ZipFile(apk) as z:
                for name in sorted(n for n in z.namelist() if n.endswith(".dex")):
                    raw_dexs.append((name, z.read(name)))
        elif dex_dir:
            for name in sorted(n for n in os.listdir(dex_dir) if n.endswith(".dex")):
                with open(os.path.join(dex_dir, name), "rb") as fh:
                    raw_dexs.append((name, fh.read()))
        else:
            raise ValueError("Provide --apk or --dex-dir")

        self.classes: Dict[str, ClassInfo] = {}
        self.subclasses: Dict[str, List[ClassInfo]] = defaultdict(list)
        self.string_hits: Dict[str, Set[str]] = defaultdict(set)

        for _, blob in raw_dexs:
            dex = DEX(blob)
            for c in dex.get_classes():
                cdesc = c.get_name()
                super_desc = c.get_superclassname() or ""
                ifaces = list(c.get_interfaces())
                fields = [
                    FieldInfo(cdesc, f.get_name(), f.get_descriptor(), f.get_access_flags_string())
                    for f in c.get_fields()
                ]
                methods = [
                    MethodInfo(cdesc, m.get_name(), normalize_desc(m.get_descriptor()), m.get_access_flags_string(), m)
                    for m in c.get_methods()
                ]
                ci = ClassInfo(cdesc, super_desc, ifaces, fields, methods)
                self.classes[cdesc] = ci
                self.subclasses[super_desc].append(ci)
        self.load_seconds = time.time() - t0

    def get(self, name_or_desc: str) -> Optional[ClassInfo]:
        return self.classes.get(to_desc(name_or_desc))

    def find_classes_with_string(self, needle: str) -> List[ClassInfo]:
        hits: List[ClassInfo] = []
        for ci in self.classes.values():
            for m in ci.methods:
                code = m.obj.get_code()
                if not code:
                    continue
                if any(needle in s for s in m.strings):
                    hits.append(ci)
                    break
        return hits

    def find_classes_fast_by_string(self, needles: Sequence[str]) -> Dict[str, List[ClassInfo]]:
        """Single pass over all methods for multiple anchor strings."""
        found: Dict[str, Set[str]] = {n: set() for n in needles}
        for ci in self.classes.values():
            for m in ci.methods:
                code = m.obj.get_code()
                if not code:
                    continue
                strs = m.strings
                if not strs:
                    continue
                for n in needles:
                    if ci.desc not in found[n] and any(n in s for s in strs):
                        found[n].add(ci.desc)
        return {n: [self.classes[d] for d in sorted(ds)] for n, ds in found.items()}


@dataclass
class Report:
    symbols: Dict[str, Optional[str]] = field(default_factory=dict)
    bools: Dict[str, bool] = field(default_factory=dict)
    status: Dict[str, str] = field(default_factory=dict)  # OK / OPTIONAL / AMBIGUOUS / MISSING
    notes: Dict[str, str] = field(default_factory=dict)
    candidates: Dict[str, str] = field(default_factory=dict)

    def set(self, key: str, value: Optional[str], note: str = "", optional: bool = False) -> None:
        self.symbols[key] = value
        if value is not None:
            self.status[key] = "OK"
        else:
            self.status[key] = "OPTIONAL" if optional else "MISSING"
        if note:
            self.notes[key] = note

    def pick_one(self, key: str, items: Sequence[Tuple[str, str]], optional: bool = False) -> Optional[str]:
        """items: list of (value, description). Sets OK iff exactly one unique value."""
        uniq: Dict[str, str] = {}
        for v, desc in items:
            uniq.setdefault(v, desc)
        if len(uniq) == 1:
            val, desc = next(iter(uniq.items()))
            self.symbols[key] = val
            self.status[key] = "OK"
            self.notes[key] = desc
            return val
        self.symbols[key] = None
        if len(uniq) == 0:
            self.status[key] = "OPTIONAL" if optional else "MISSING"
            self.notes[key] = "no match"
        else:
            self.status[key] = "AMBIGUOUS"
            self.notes[key] = "candidates=" + ", ".join(sorted(uniq.keys()))
        return None


def unique_class(idx: DexIndex, items: Sequence[ClassInfo]) -> List[Tuple[str, str]]:
    return [(c.java, f"class {c.java}") for c in items]


def normalize_desc(desc: str) -> str:
    return desc.replace(" ", "")


def parse_field_ref(ref: str) -> Optional[Tuple[str, str, str]]:
    # e.g. Lt97;->q I
    m = re.match(r"^(L[^;]+;)->([^\s]+)\s+(\S+)$", ref)
    if not m:
        return None
    return m.group(1), m.group(2), m.group(3)


def parse_call_ref(ref: str) -> Optional[Tuple[str, str, str]]:
    # e.g. Lh58;->n()V or Lfoo;->bar(La; Lb;)V
    m = re.match(r"^(L[^;]+;)->([^\(]+)(\(.*\)\S+)$", ref)
    if not m:
        return None
    return m.group(1), m.group(2), normalize_desc(m.group(3))


def resolve_all(idx: DexIndex) -> Report:
    r = Report()

    # Anchor strings scanned in a single pass across all DEX classes.
    anchor_strings = [
        "panoramic_forced_disable_state",
        "OplusStackRecentsConfig",
        "createHomeAnimationFactory(), getHomeIntent",
        "MultiStateCallback#setStateOnUiThread",
        "simulateUpSlide ignored due to PreStartAnimRunning",
        "mTaskAnimationManager",
        "mDeviceState",
        "mOverviewComponentObserver is not init.",
        "resetTriggerPanel() mCanceled=",
        "#animateToProgressInternal(",
        "finishCurrentTransitionToHome",
        "reset(), isForceSkipSetCurrentTaskAtReset:",
        "SWIPE_TO_HOME",
        "isVerticalClip: ",
        "getDefaultHome from Settings cache:",
    ]
    shits = idx.find_classes_fast_by_string(anchor_strings)

    # ---- Fixed un-obfuscated anchors ----
    swipe_handler = idx.get("com.oplus.quickstep.gesture.c")
    fallback_rv = idx.get("com.android.quickstep.fallback.FallbackRecentsView")
    recents_act = idx.get("com.android.quickstep.RecentsActivity")
    tis = idx.get("com.android.quickstep.TouchInteractionService")
    lifecycle = idx.get("com.android.quickstep.AbsSwipeUpHandler$1")
    end_target = idx.get("com.android.quickstep.GestureState$GestureEndTarget")
    multi_trigger = idx.get("com.oplus.quickstep.rapidreaction.widget.MultiTriggerPanelView")
    stack_tv = idx.get("com.android.quickstep.views.OplusStackTaskView")
    thumb_impl = idx.get("com.android.quickstep.views.OplusTaskThumbnailViewImpl")
    oplus_paged = idx.get("com.oplus.quickstep.views.a")
    oplus_task_view = idx.get("com.android.quickstep.views.a")
    stack_settings = idx.get("com.oplus.quickstep.common.settingsvalue.a")
    preset_enum = idx.get("com.oplus.quickstep.v2.layouteffect.LayoutEffectEngineManager$ActivePreset")
    runtime_enum = idx.get("com.oplus.quickstep.v2.layouteffect.LayoutEffectEngineManager$RuntimeState")
    anim_type = idx.get("com.oplus.animation.core.controller.AnimationType")

    if not all([swipe_handler, fallback_rv, recents_act, tis, lifecycle, end_target, multi_trigger,
                stack_tv, thumb_impl, oplus_paged, stack_settings, preset_enum, runtime_enum]):
        missing = [n for n, v in [
            ("gesture.c", swipe_handler), ("FallbackRecentsView", fallback_rv),
            ("RecentsActivity", recents_act), ("TouchInteractionService", tis),
            ("AbsSwipeUpHandler$1", lifecycle), ("GestureEndTarget", end_target),
            ("MultiTriggerPanelView", multi_trigger), ("OplusStackTaskView", stack_tv),
            ("OplusTaskThumbnailViewImpl", thumb_impl), ("oplus.views.a", oplus_paged),
            ("stack_settings", stack_settings), ("ActivePreset", preset_enum),
            ("RuntimeState", runtime_enum),
        ] if not v]
        raise RuntimeError(f"Missing fixed anchor classes: {missing}")

    assert swipe_handler and fallback_rv and recents_act and tis and lifecycle and end_target
    assert multi_trigger and stack_tv and thumb_impl and oplus_paged and stack_settings
    assert preset_enum and runtime_enum

    r.set("swipeHandlerClass", swipe_handler.java, "fixed anchor")
    abs_swipe = idx.get(swipe_handler.super_desc)
    assert abs_swipe
    r.set("swipeBaseClass", abs_swipe.java, "super(gesture.c)")
    logic_base = idx.get(abs_swipe.super_desc)
    assert logic_base

    rv_base = idx.get(fallback_rv.super_desc)
    assert rv_base
    r.set("recentsViewBaseClass", rv_base.java, "super(FallbackRecentsView)")
    rv_grand = idx.get(rv_base.super_desc)

    trigger_base = idx.get(multi_trigger.super_desc)
    assert trigger_base
    base_tis = idx.get(tis.super_desc)
    assert base_tis

    # ---- Hook 1: Trigger panel & predicate ----
    r.pick_one("triggerPanelField", [
        (f.name, f"field {f.desc} on gesture.c")
        for f in swipe_handler.fields_by_desc(trigger_base.desc, static=False)
    ])
    # Predicate g0: synthetic Predicate class implementing java.util.function.Predicate with field of gesture.c
    pred_cands = []
    for ci in idx.classes.values():
        if "Ljava/util/function/Predicate;" not in ci.ifaces:
            continue
        if len(ci.java) > 6 or "." in ci.java:
            continue
        cfields = ci.fields_by_desc(swipe_handler.desc, static=False)
        if not cfields:
            continue
        if any(m.name == "test" and m.desc == "(Ljava/lang/Object;)Z" for m in ci.methods):
            if len(ci.fields) <= 2:
                pred_cands.append((ci, cfields))
    # Prefer the predicate referenced inside gesture.c methods
    used_preds = set()
    for m in swipe_handler.methods:
        for _, ref in m.call_refs:
            pc = parse_call_ref(ref)
            if pc and pc[1] == "<init>":
                used_preds.add(pc[0])
    filtered_preds = [(ci, cf) for ci, cf in pred_cands if ci.desc in used_preds] or pred_cands
    # Narrow further: predicates referenced together with onActivityInit / weak ref or case-less/1-int
    if len(filtered_preds) > 1:
        narrowed = []
        for ci, cf in filtered_preds:
            int_fields = ci.fields_by_desc("I", static=False)
            if len(ci.fields) == 1 or (len(ci.fields) == 2 and len(int_fields) == 1):
                narrowed.append((ci, cf))
        if narrowed:
            filtered_preds = narrowed
    pred_java = r.pick_one("predicateClass", [(ci.java, f"Predicate used by gesture.c ({len(ci.fields)} fields)") for ci, _ in filtered_preds])
    if pred_java:
        pred_ci = idx.get(pred_java)
        assert pred_ci
        r.pick_one("predicateTargetField", [(f.name, f"field {f.desc}") for f in pred_ci.fields_by_desc(swipe_handler.desc, static=False)])
        case_fields = pred_ci.fields_by_desc("I", static=False)
        r.pick_one("predicateCaseField", [(f.name, "int case selector") for f in case_fields], optional=True)

    # isMultiPanelFlagField: boolean field read inside the method that accesses triggerPanelField
    # and writes a field on MultiTriggerPanelView (J2()).
    mp_hits = []
    tp_name = r.symbols.get("triggerPanelField")
    if tp_name:
        tp_ref = f"{swipe_handler.desc}->{tp_name} {trigger_base.desc}"
        for m in swipe_handler.methods:
            frefs = m.field_refs
            has_tp = any(ref == tp_ref for _, ref in frefs)
            has_mpv_write = any(op == "iput" and multi_trigger.desc in ref for op, ref in frefs)
            if has_tp and has_mpv_write:
                for wop, wref in frefs:
                    pf = parse_field_ref(wref)
                    if wop == "iget-boolean" and pf and pf[0] == swipe_handler.desc and pf[2] == "Z":
                        mp_hits.append((pf[1], f"bool read in {m.name} alongside {tp_name} and MultiTriggerPanelView"))
        if not mp_hits:
            for m in swipe_handler.methods:
                frefs = m.field_refs
                for i, (op, ref) in enumerate(frefs):
                    if op == "iget-object" and ref == tp_ref:
                        for wop, wref in frefs[max(0, i - 4): i + 5]:
                            pf = parse_field_ref(wref)
                            if pf and pf[0] == swipe_handler.desc and pf[2] == "Z" and wop in ("iput-boolean", "iget-boolean"):
                                mp_hits.append((pf[1], f"bool co-accessed with {tp_name} in {m.name}"))
    if mp_hits:
        unique_mp = sorted({name for name, _ in mp_hits})
        if len(unique_mp) > 1:
            init_written: Set[str] = set()
            for im in swipe_handler.methods_named("<init>"):
                for op, ref in im.field_refs:
                    if op == "iput-boolean":
                        pf = parse_field_ref(ref)
                        if pf and pf[0] == swipe_handler.desc and pf[2] == "Z":
                            init_written.add(pf[1])
            narrowed = [(n, "read in trigger panel method and written in <init>") for n in unique_mp if n in init_written]
            if narrowed:
                r.pick_one("multiPanelFlagField", narrowed)
            else:
                counts: Dict[str, int] = defaultdict(int)
                for name, _ in mp_hits:
                    counts[name] += 1
                top_count = max(counts.values())
                top = [(n, f"co-accessed {counts[n]}x with {tp_name}") for n, c in counts.items() if c == top_count]
                r.pick_one("multiPanelFlagField", top)
        else:
            r.pick_one("multiPanelFlagField", mp_hits)
    else:
        r.set("multiPanelFlagField", None, "not found near triggerPanelField")

    # swipeActivityInterfaceField & swipeActivityField
    stateful_act_desc = "Lcom/android/launcher3/statemanager/StatefulActivity;"
    r.pick_one("swipeActivityField", [
        (f.name, f"field {f.desc} on {abs_swipe.java}")
        for f in abs_swipe.fields_by_desc(stateful_act_desc, static=False)
    ])
    # ActivityInterface field on abs_swipe: type has method k() -> StatefulActivity (or subclass)
    iface_cands = []
    for f in abs_swipe.fields:
        if f.is_static or not f.desc.startswith("L"):
            continue
        tci = idx.get(f.desc)
        if not tci:
            continue
        if tci.methods_named("k") and any(m.desc.startswith("()") and "Activity" in m.desc for m in tci.methods_named("k")):
            iface_cands.append((f.name, f"type {tci.java} has k()", tci))
    r.pick_one("swipeActivityInterfaceField", [(n, d) for n, d, _ in iface_cands])
    base_act_iface: Optional[ClassInfo] = None
    if len(iface_cands) == 1:
        base_act_iface = iface_cands[0][2]
        r.set("baseActivityInterfaceClass", base_act_iface.java, "type of swipeActivityInterfaceField")

    # fallbackSwipeClass: subclass of gesture.c containing createHomeAnimationFactory log string
    fb_cands = [
        c for c in shits["createHomeAnimationFactory(), getHomeIntent"]
        if c.super_desc == swipe_handler.desc
    ]
    fb_java = r.pick_one("fallbackSwipeClass", unique_class(idx, fb_cands))
    fb_ci = idx.get(fb_java) if fb_java else None

    # remoteTargetClass: ([L<X>;)Z method on fallbackSwipeClass (y1)
    rt_cands = []
    if fb_ci:
        for m in fb_ci.methods:
            mm = re.match(r"^\(\[L([^;]+;)\)Z$", m.desc)
            if mm and not m.is_static and m.name == "y1":
                rt_cands.append((to_java("L" + mm.group(1)), f"param of {fb_ci.java}.{m.name}"))
        if not rt_cands:
            for m in fb_ci.methods:
                mm = re.match(r"^\(\[L([^;]+;)\)Z$", m.desc)
                if mm and not m.is_static:
                    rt_cands.append((to_java("L" + mm.group(1)), f"param of {fb_ci.java}.{m.name}"))
    rt_java = r.pick_one("remoteTargetClass", rt_cands)
    rt_ci = idx.get(rt_java) if rt_java else None

    # fallbackTaskAppearedMethod
    if fb_ci and rt_ci:
        arr_desc = f"([{rt_ci.desc})Z"
        r.pick_one("fallbackTaskAppearedMethod", [
            (m.name, f"{m.desc} on {fb_ci.java}") for m in fb_ci.methods_by_desc(arr_desc, static=False)
        ])

    # ---- Hook 2: Surface visibility ----
    if fb_ci and rt_ci:
        sp_cands = []
        for m in fb_ci.methods:
            mm = re.match(r"^\((L[^;]+;)" + re.escape(rt_ci.desc) + r"FF\)V$", m.desc)
            if mm and not m.is_static:
                sp_cands.append((to_java(mm.group(1)), f"via {fb_ci.java}.{m.name}"))
        sp_java = r.pick_one("surfacePropertiesClass", sp_cands)
        if sp_java:
            sp_ci = idx.get(sp_java)
            assert sp_ci
            r.pick_one("homeTransformMethod", [
                (m.name, f"{m.desc} on {fb_ci.java}")
                for m in fb_ci.methods_by_desc(f"({sp_ci.desc}{rt_ci.desc}FF)V", static=False)
            ])
            show_cands = []
            for m in sp_ci.methods_by_desc("()V", static=False):
                if any("setShow" in s for s in m.strings):
                    show_cands.append((m.name, "contains setShow string"))
            if not show_cands:
                # Fallback: method m()V calling SurfaceControl$Transaction.show
                for m in sp_ci.methods_by_desc("()V", static=False):
                    if any("show(" in ref for _, ref in m.call_refs):
                        show_cands.append((m.name, "calls Transaction.show"))
            if not show_cands:
                for m in sp_ci.methods_by_desc("()V", static=False):
                    if m.name == "m":
                        show_cands.append((m.name, "fallback name m()V"))
            r.pick_one("surfaceShowMethod", show_cands)

    r.pick_one("endRunningAnimMethod", [
        (m.name, f"contains 'end ' in {m.desc}")
        for m in swipe_handler.methods_by_desc("(Z)V", static=False)
        if any(s == "end " for s in m.strings)
    ])
    r.pick_one("finishToHomeMethod", [
        (m.name, f"contains 'finishCurrentTransitionToHome' in {m.desc}")
        for m in swipe_handler.methods_by_desc("()V", static=False)
        if any("finishCurrentTransitionToHome" in s for s in m.strings)
    ])

    # ---- homeObserverClass (Panorama + HomeKey + HomeTarget) ----
    ho_cands = shits["panoramic_forced_disable_state"]
    ho_java = r.pick_one("homeObserverClass", unique_class(idx, ho_cands))
    ho_ci = idx.get(ho_java) if ho_java else None
    if ho_ci:
        refresh_ms = [
            m for m in ho_ci.methods_by_desc("()V", static=False)
            if any("panoramic_forced_disable_state" in s for s in m.strings)
        ]
        r.pick_one("homeObserverRefreshMethod", [
            (m.name, "contains panoramic_forced_disable_state") for m in refresh_ms
        ])
        r.pick_one("homeObserverCurrentMethod", [
            (m.name, "static ()ComponentName with Settings cache log")
            for m in ho_ci.methods_by_desc("()Landroid/content/ComponentName;", static=True)
            if any("getDefaultHome from Settings cache:" in s for s in m.strings)
        ])
        r.pick_one("homeObserverIsOtherDeskMethod", [
            (m.name, "static ()Z referencing com.android.launcher")
            for m in ho_ci.methods_by_desc("()Z", static=True)
            if any("com.android.launcher" in s for s in m.strings)
        ])
        # mHomeIntent: Intent field on which n() invokes Intent.setComponent(...)
        intent_hits = []
        same_hits = []
        if len(refresh_ms) == 1:
            rm = refresh_ms[0]
            code = rm.obj.get_code()
            if code:
                insns = list(code.get_bc().get_instructions())
                last_intent_field = None
                for ins in insns:
                    op = ins.get_name()
                    out = ins.get_output()
                    if op == "iget-object":
                        pf = parse_field_ref(out.split(", ")[-1].strip())
                        if pf and pf[0] == ho_ci.desc and pf[2] == "Landroid/content/Intent;":
                            last_intent_field = pf[1]
                    elif op.startswith("invoke-") and "Landroid/content/Intent;->setComponent(" in out and last_intent_field:
                        intent_hits.append((last_intent_field, "receiver of Intent.setComponent in refresh()"))
                    elif op.startswith("invoke-"):
                        last_intent_field = None
                # mIsHomeAndOverviewSame: boolean written right after assigning activityInterface field
                frefs = rm.field_refs
                for i, (op, ref) in enumerate(frefs):
                    if op == "iput-boolean":
                        pf = parse_field_ref(ref)
                        if pf and pf[0] == ho_ci.desc and pf[2] == "Z":
                            prev = parse_field_ref(frefs[i - 1][1]) if i > 0 and frefs[i - 1][0] == "iput-object" else None
                            if prev and prev[0] == ho_ci.desc and prev[2] != "Ljava/lang/String;" and prev[2] != "Landroid/content/Intent;":
                                same_hits.append((pf[1], f"bool written right after {prev[1]} ({prev[2]}) in refresh()"))
        r.pick_one("homeObserverIntentField", intent_hits or [
            (f.name, "Intent field on homeObserver")
            for f in ho_ci.fields_by_desc("Landroid/content/Intent;", static=False)
        ])
        r.set("tisSimulateUpSlideMethod", None, optional=False)
        sim_methods = [
            m for m in base_tis.methods_by_desc("(Z)V", static=False)
            if any("simulateUpSlide ignored due to PreStartAnimRunning" in s for s in m.strings)
        ]
        r.pick_one("tisSimulateUpSlideMethod", [(m.name, "simulateUpSlide log string") for m in sim_methods])
        r.pick_one("homeObserverSameField", same_hits)

    # ---- Hook 5: TouchInteractionService helpers ----
    if ho_ci:
        r.pick_one("tisObserverField", [
            (f.name, f"field {ho_ci.java} on {base_tis.java}")
            for f in base_tis.fields_by_desc(ho_ci.desc, static=False)
        ])
    ds_methods = [
        m for m in base_tis.methods
        if m.desc.startswith("()") and not m.is_static and any(s == "mDeviceState" for s in m.strings)
    ]
    r.pick_one("tisGetDeviceStateMethod", [(m.name, f"{m.desc} log 'mDeviceState'") for m in ds_methods])
    ds_java = r.pick_one("deviceStateClass", [
        (to_java(m.desc[2:]), f"return of {base_tis.java}.{m.name}") for m in ds_methods
    ])
    ds_ci = idx.get(ds_java) if ds_java else None

    tam_methods = [
        m for m in base_tis.methods
        if m.desc.startswith("()") and not m.is_static and any(s == "mTaskAnimationManager" for s in m.strings)
    ]
    r.pick_one("tisGetTaskAnimMgrMethod", [(m.name, f"{m.desc} log 'mTaskAnimationManager'") for m in tam_methods])
    tam_java = r.pick_one("taskAnimManagerClass", [
        (to_java(m.desc[2:]), f"return of {base_tis.java}.{m.name}") for m in tam_methods
    ])
    tam_ci = idx.get(tam_java) if tam_java else None
    if tam_ci:
        # isRecentsAnimationRunning: ()Z called in simulateUpSlide on TaskAnimationManager
        sim_m_list = base_tis.methods_named(r.symbols["tisSimulateUpSlideMethod"] or "")
        run_cands = []
        if sim_m_list:
            for _, ref in sim_m_list[0].call_refs:
                pc = parse_call_ref(ref)
                if pc and pc[0] == tam_ci.desc and pc[2] == "()Z":
                    run_cands.append((pc[1], f"called by {base_tis.java}.{sim_m_list[0].name}"))
        if not run_cands:
            for m in tam_ci.methods_by_desc("()Z", static=False):
                run_cands.append((m.name, f"()Z on {tam_ci.java}"))
        r.pick_one("taskAnimRunningMethod", run_cands)

    # logicDeviceField, deviceIsGesturalMethod, deviceIsButtonNavMethod, rotHelperClass
    if ds_ci:
        r.pick_one("logicDeviceField", [
            (f.name, f"field {ds_ci.java} on {logic_base.java}")
            for f in logic_base.fields_by_desc(ds_ci.desc, static=False)
        ])
        # isButtonNavMode: ()Z called right after logging ", isButtonNavMode = " in canStartSystemGesture
        btn_cands = []
        for m in ds_ci.methods_by_desc("()Z", static=False):
            code = m.obj.get_code()
            if not code:
                continue
            insns = list(code.get_bc().get_instructions())
            for i, ins in enumerate(insns):
                if ins.get_name().startswith("const-string") and "isButtonNavMode" in ins.get_output():
                    for nxt in insns[i + 1: i + 5]:
                        if nxt.get_name().startswith("invoke-"):
                            pc = parse_call_ref(nxt.get_output().split(", ")[-1].strip())
                            if pc and pc[0] == ds_ci.desc and pc[2] == "()Z":
                                btn_cands.append((pc[1], f"after 'isButtonNavMode' log in {m.name}"))
                                break
        r.pick_one("deviceIsButtonNavMethod", btn_cands)
        # isFullyGesturalNavMode: ()Z referencing NavigationMode.NO_BUTTON (or fallback g()Z)
        gest_cands = []
        for m in ds_ci.methods_by_desc("()Z", static=False):
            if any("NO_BUTTON" in ref for _, ref in m.field_refs):
                gest_cands.append((m.name, "refs NO_BUTTON"))
        if not gest_cands:
            for m in ds_ci.methods_by_desc("()Z", static=False):
                if m.name == "g" and not m.strings:
                    gest_cands.append((m.name, "fallback g()Z (no log strings)"))
        r.pick_one("deviceIsGesturalMethod", gest_cands)

        # rotHelperClass: field on deviceStateClass with getActiveRotation()I and displayRotation int field
        rh_cands = []
        for f in ds_ci.fields:
            if f.is_static or not f.desc.startswith("L"):
                continue
            tci = idx.get(f.desc)
            if not tci:
                continue
            if any(m.desc == "()I" and any("getActiveRotation" in s or "rotation" in s.lower() for s in m.strings) for m in tci.methods) or (
                tci.java == "hm9" or len(tci.fields_by_desc("I", static=False)) >= 3
            ):
                if f.desc == tis.field("i0").desc if tis.field("i0") else False:
                    rh_cands.append((f.name, tci))
        # Better anchor: TouchInteractionService has field of rotHelper type AND deviceState has field of same type
        tis_field_descs = {f.desc for f in tis.fields if not f.is_static and f.desc.startswith("L") and len(to_java(f.desc)) <= 5}
        shared_rh = [
            f for f in ds_ci.fields
            if not f.is_static and f.desc in tis_field_descs
        ]
        if len(shared_rh) == 1:
            rh_field = shared_rh[0]
            rh_ci = idx.get(rh_field.desc)
            assert rh_ci
            r.set("deviceRotHelperField", rh_field.name, f"shared with TouchInteractionService ({rh_ci.java})")
            r.set("rotHelperClass", rh_ci.java, "type shared by deviceState and TouchInteractionService")
            # Active rotation method: called via invoke-virtual in gesture.c / fb_ci or fallback name c()I
            act_cands = [(m.name, "()I on rotHelper") for m in rh_ci.methods_by_desc("()I", static=False) if m.name == "c"]
            r.pick_one("rotHelperActiveRotMethod", act_cands)
            r.pick_one("rotHelperDisplayRotField", [
                (f.name, "int displayRotation") for f in rh_ci.fields_by_desc("I", static=False) if f.name == "r"
            ])
        else:
            r.set("rotHelperClass", None, f"shared candidates={[f.desc for f in shared_rh]}")

    # amwClass: singleton with static field of self type + method (Z)RunningTaskInfo
    amw_cands = []
    for ci in idx.classes.values():
        if len(ci.java) > 5 or "." in ci.java:
            continue
        if not ci.fields_by_desc(ci.desc, static=True):
            continue
        ms = ci.methods_by_desc("(Z)Landroid/app/ActivityManager$RunningTaskInfo;", static=False)
        if ms:
            amw_cands.append((ci, ms))
    amw_java = r.pick_one("amwClass", [(ci.java, "singleton with (Z)RunningTaskInfo") for ci, _ in amw_cands])
    if amw_java:
        amw_ci = idx.get(amw_java)
        assert amw_ci
        r.pick_one("amwInstanceField", [
            (f.name, "static singleton field") for f in amw_ci.fields_by_desc(amw_ci.desc, static=True)
        ])
        r.pick_one("amwGetRunningTaskMethod", [
            (m.name, m.desc) for m in amw_ci.methods_by_desc("(Z)Landroid/app/ActivityManager$RunningTaskInfo;", static=False)
        ])

    # ---- Hook 3: RectTransformHelper & AnimationType ----
    if anim_type and rt_ci:
        rth_cands = []
        for ci in idx.classes.values():
            if ci.fields_by_desc(anim_type.desc, static=False) and ci.methods_by_desc(f"(I{rt_ci.desc})Z", static=False):
                rth_cands.append(ci)
        rth_java = r.pick_one("rectTransformHelperClass", unique_class(idx, rth_cands))
        if rth_java:
            rth_ci = idx.get(rth_java)
            assert rth_ci
            r.pick_one("rectTransformAnimTypeField", [
                (f.name, f.desc) for f in rth_ci.fields_by_desc(anim_type.desc, static=False)
            ])
            r.pick_one("rectTransformIsAppTargetMethod", [
                (m.name, m.desc) for m in rth_ci.methods_by_desc(f"(I{rt_ci.desc})Z", static=False)
            ])
        r.set("swipeToHomeEnumClass", anim_type.java, "AnimationType class present")
        # Find SWIPE_TO_HOME sput-object in AnimationType.<clinit>
        enum_field = None
        for m in anim_type.methods_named("<clinit>"):
            code = m.obj.get_code()
            if not code:
                continue
            last_str = None
            for ins in code.get_bc().get_instructions():
                if ins.get_name().startswith("const-string"):
                    parts = ins.get_output().split(", ", 1)
                    if len(parts) == 2:
                        last_str = parts[1].strip().strip("'\"")
                elif ins.get_name() == "sput-object" and last_str == "SWIPE_TO_HOME":
                    tok = ins.get_output().split(", ")[-1].strip()
                    pf = parse_field_ref(tok)
                    if pf:
                        enum_field = pf[1]
                        break
        r.set("swipeToHomeEnumField", enum_field, "sput-object after 'SWIPE_TO_HOME' in <clinit>")

    if rt_ci:
        # activityType field on remoteTargetClass: read and compared against 2 (ACTIVITY_TYPE_HOME)
        r.pick_one("remoteTargetActivityTypeField", [
            (f.name, "int field on remoteTargetClass")
            for f in rt_ci.fields_by_desc("I", static=False) if f.name == "s"
        ])

    # ---- Hook 4: Configuration recreation ----
    sc_cands = shits["MultiStateCallback#setStateOnUiThread"]
    sc_java = r.pick_one("stateCallbackClass", unique_class(idx, sc_cands))
    if sc_java:
        sc_ci = idx.get(sc_java)
        assert sc_ci
        r.pick_one("stateCallbackRawField", [
            (f.name, "sole int field mState") for f in sc_ci.fields_by_desc("I", static=False)
        ])
        r.pick_one("stateCallbackSetMethod", [
            (m.name, "log MultiStateCallback#setStateOnUiThread")
            for m in sc_ci.methods_by_desc("(I)V", static=False)
            if any("MultiStateCallback#setStateOnUiThread" in s for s in m.strings)
        ])
        r.pick_one("swipeStateCallbackField", [
            (f.name, f"field {sc_ci.java} on {abs_swipe.java}")
            for f in abs_swipe.fields_by_desc(sc_ci.desc, static=False)
        ])

    r.pick_one("lifecycleOwnerField", [
        (f.name, f"field {swipe_handler.java} on AbsSwipeUpHandler$1")
        for f in lifecycle.fields_by_desc(swipe_handler.desc, static=False)
    ])
    # swipeRecentsControllerField: param 0 type of onRecentsAnimationStart
    ctrl_cands = []
    for m in swipe_handler.methods_named("onRecentsAnimationStart"):
        mm = re.match(r"^\((L[^;]+;)L[^;]+;\)V$", m.desc)
        if mm:
            ctrl_type = mm.group(1)
            for f in abs_swipe.fields_by_desc(ctrl_type, static=False):
                ctrl_cands.append((f.name, f"matches onRecentsAnimationStart param 0 ({to_java(ctrl_type)})"))
    r.pick_one("swipeRecentsControllerField", ctrl_cands)
    r.pick_one("swipeActivityInitField", [
        (f.name, f"field with mIsRegistered on {abs_swipe.java}")
        for f in abs_swipe.fields
        if not f.is_static and f.desc.startswith("L") and idx.get(f.desc)
        and idx.get(f.desc).field("mIsRegistered") is not None
    ])
    # swipeResetListenersMethod: ()V calling setOnApplyWindowInsetsListener
    reset_ms = [
        m for m in abs_swipe.methods_by_desc("()V", static=False)
        if any("setOnApplyWindowInsetsListener" in ref for _, ref in m.call_refs)
    ]
    r.pick_one("swipeResetListenersMethod", [
        (m.name, "()V calling setOnApplyWindowInsetsListener") for m in reset_ms
    ])
    # fallbackRecentsFieldOnSwipe: recentsView field read inside resetLauncherListeners (f0)
    rv_target_desc = rv_grand.desc if rv_grand else rv_base.desc
    rv_cands = []
    if len(reset_ms) == 1:
        for op, ref in reset_ms[0].field_refs:
            pf = parse_field_ref(ref)
            if op == "iget-object" and pf and pf[0] == abs_swipe.desc and pf[2] == rv_target_desc:
                rv_cands.append((pf[1], f"read in {abs_swipe.java}.{reset_ms[0].name}"))
    if not rv_cands:
        rv_cands = [
            (f.name, f"field {to_java(rv_target_desc)} on {abs_swipe.java}")
            for f in abs_swipe.fields_by_desc(rv_target_desc, static=False)
        ]
    r.pick_one("fallbackRecentsFieldOnSwipe", rv_cands)
    # swipeUiStatesField / swipeInvalidatedField via MultiStateCallback bitmask names in <clinit>
    clinit_flags: Dict[str, str] = {}
    for m in abs_swipe.methods_named("<clinit>"):
        code = m.obj.get_code()
        if not code:
            continue
        last_str = None
        for ins in code.get_bc().get_instructions():
            op = ins.get_name()
            if op.startswith("const-string"):
                parts = ins.get_output().split(", ", 1)
                if len(parts) == 2:
                    last_str = parts[1].strip().strip("'\"")
            elif op == "sput" and last_str:
                pf = parse_field_ref(ins.get_output().split(", ")[-1].strip())
                if pf and pf[0] == abs_swipe.desc and pf[2] == "I":
                    clinit_flags[last_str] = pf[1]
    # Also scan static int fields named in reset/init methods if needed
    r.set("swipeInvalidatedField", clinit_flags.get("STATE_HANDLER_INVALIDATED") or (
        "e1" if abs_swipe.field("e1") and abs_swipe.field("e1").is_static and abs_swipe.field("e1").desc == "I" else None
    ), "bitmask on AbsSwipeUpHandler")
    r.set("swipeUiStatesField", clinit_flags.get("LAUNCHER_UI_STATES") or (
        "t1" if abs_swipe.field("t1") and abs_swipe.field("t1").is_static and abs_swipe.field("t1").desc == "I" else None
    ), "bitmask on AbsSwipeUpHandler")

    r.pick_one("swipeInitStatesMethod", [
        (m.name, "()V creating MultiStateCallback")
        for m in abs_swipe.methods_by_desc("()V", static=False)
        if sc_java and any(to_desc(sc_java) in ref and "<init>" in ref for _, ref in m.call_refs)
    ])

    # ---- Hook 6: Gesture animation ----
    r.pick_one("swipeAnimateMethod", [
        (m.name, "log #animateToProgressInternal(")
        for m in swipe_handler.methods
        if any("#animateToProgressInternal(" in s for s in m.strings)
    ])
    r.pick_one("swipeParallelAnimField", [
        (f.name, "Animator field on absSwipe")
        for f in abs_swipe.fields_by_desc("Landroid/animation/Animator;", static=False)
        if f.name == "o0"
    ])
    # triggerSelectedTypeField & TriggerFocusHook (t97)
    t_listeners = []
    for ci in idx.subclasses.get("Lcom/android/launcher3/anim/AnimationSuccessListener;", []):
        if ci.fields_by_desc(swipe_handler.desc, static=False) and ci.fields_by_desc(rv_base.desc, static=False):
            t_listeners.append(ci)
    tl_java = r.pick_one("triggerListenerClass", unique_class(idx, t_listeners), optional=True)
    if tl_java:
        tl_ci = idx.get(tl_java)
        assert tl_ci
        r.pick_one("triggerListenerHandlerField", [
            (f.name, f"field {swipe_handler.java}") for f in tl_ci.fields_by_desc(swipe_handler.desc, static=False)
        ], optional=True)
        r.pick_one("triggerListenerTypeField", [
            (f.name, "sole int field") for f in tl_ci.fields_by_desc("I", static=False)
        ], optional=True)
        if rv_grand:
            r.set("triggerFocusRecentsBaseClass", rv_grand.java, "super(recentsViewBaseClass)")
        # Inspect onAnimationStart to discover triggerSelectedTypeField written on gesture.c
        sel_writes = []
        for m in tl_ci.methods_named("onAnimationStart"):
            for op, ref in m.field_refs:
                pf = parse_field_ref(ref)
                if op == "iput" and pf and pf[0] == swipe_handler.desc and pf[2] == "I":
                    sel_writes.append((pf[1], f"written by {tl_ci.java}.onAnimationStart"))
        r.pick_one("triggerSelectedTypeField", sel_writes)
    reset_tp = [
        (m.name, "log resetTriggerPanel() mCanceled=")
        for m in swipe_handler.methods_by_desc("()V", static=False)
        if any("resetTriggerPanel() mCanceled=" in s for s in m.strings)
    ]
    r.pick_one("resetTriggerPanelMethod", reset_tp, optional=True)

    # fallbackPendingHomeFactoryField: field on fallbackSwipeClass matching M2/L2 param 0
    if fb_ci and rt_ci:
        factory_cands = []
        for m in fb_ci.methods:
            mm = re.match(r"^\((L[^;]+;)" + re.escape(rt_ci.desc) + r"\)V$", m.desc)
            if mm and not m.is_static and any("createHomeAnimationFactory" in s for s in m.strings):
                factory_cands.append((m.name, mm.group(1)))
        if len(factory_cands) == 1:
            m_name, fac_desc = factory_cands[0]
            r.pick_one("fallbackPendingHomeFactoryField", [
                (f.name, f"field {to_java(fac_desc)}") for f in fb_ci.fields_by_desc(fac_desc, static=False)
            ])
            r.set("fallbackStartHomeMethod", m_name, f"({to_java(fac_desc)}, {rt_ci.java})V")
            r.set("homeFactoryClass", to_java(fac_desc), "createHomeAnimationFactory param 0")

    # swipeIsLandscapeField: boolean field set from ISwipeUpHandlerExt.isLandscape() in gesture.c.<init>
    land_hits = []
    for im in swipe_handler.methods_named("<init>"):
        code = im.obj.get_code()
        if not code:
            continue
        insns = list(code.get_bc().get_instructions())
        for i, ins in enumerate(insns):
            if "ISwipeUpHandlerExt;->isLandscape()Z" in ins.get_output():
                for nxt in insns[i + 1: i + 4]:
                    if nxt.get_name() == "iput-boolean":
                        pf = parse_field_ref(nxt.get_output().split(", ")[-1].strip())
                        if pf and pf[0] == swipe_handler.desc and pf[2] == "Z":
                            land_hits.append((pf[1], "assigned from ISwipeUpHandlerExt.isLandscape()"))
                            break
    r.pick_one("swipeIsLandscapeField", land_hits, optional=True)

    # selectedFlagClass / selectedFlagField: static boolean read in resetTriggerPanel() (i2)
    sel_flag_hits = []
    for m in swipe_handler.methods_named(r.symbols.get("resetTriggerPanelMethod") or ""):
        for op, ref in m.field_refs:
            if op == "sget-boolean":
                pf = parse_field_ref(ref)
                if pf and pf[2] == "Z":
                    sel_flag_hits.append((pf[0], pf[1]))
    # Cross-check with triggerListener.onAnimationStart sput-boolean
    if tl_java:
        tl_ci = idx.get(tl_java)
        assert tl_ci
        tl_writes = set()
        for m in tl_ci.methods_named("onAnimationStart"):
            for op, ref in m.field_refs:
                if op == "sput-boolean":
                    pf = parse_field_ref(ref)
                    if pf and pf[2] == "Z":
                        tl_writes.add((pf[0], pf[1]))
        common = [(c, f) for c, f in sel_flag_hits if (c, f) in tl_writes]
        if common:
            sel_flag_hits = common
    uniq_sf = sorted(set(sel_flag_hits))
    if len(uniq_sf) == 1:
        r.set("selectedFlagClass", to_java(uniq_sf[0][0]), "shared static bool across resetTriggerPanel & listener")
        r.set("selectedFlagField", uniq_sf[0][1], "isInSelected flag")
    else:
        r.set("selectedFlagClass", None, f"candidates={uniq_sf}", optional=True)
        r.set("selectedFlagField", None, f"candidates={uniq_sf}", optional=True)

    # ---- Hook 7: Landscape orientation ----
    if base_act_iface:
        # FallbackRecentsView.<init> reads the RecentsActivityInterface singleton via sget-object.
        rai_cands = []
        for m in fallback_rv.methods_named("<init>"):
            for op, ref in m.field_refs:
                if op == "sget-object":
                    pf = parse_field_ref(ref)
                    if pf and pf[0] == pf[2]:
                        tci = idx.get(pf[0])
                        if tci and (tci.super_desc == base_act_iface.desc or (
                            idx.get(tci.super_desc) and idx.get(tci.super_desc).super_desc == base_act_iface.desc
                        )):
                            rai_cands.append((tci.java, f"singleton read in FallbackRecentsView.<init> ({pf[1]})"))
        if not rai_cands:
            for ci in idx.classes.values():
                sup = idx.get(ci.super_desc)
                if (ci.super_desc == base_act_iface.desc or (sup and sup.super_desc == base_act_iface.desc)) and ci.fields_by_desc(ci.desc, static=True):
                    rai_cands.append((ci.java, "static self singleton extending BaseActivityInterface"))
        rai_java = r.pick_one("recentsActivityInterfaceClass", rai_cands)
        if rai_java:
            rai_ci = idx.get(rai_java)
            assert rai_ci
            r.pick_one("recentsInterfaceInstanceField", [
                (f.name, "static singleton field") for f in rai_ci.fields_by_desc(rai_ci.desc, static=True)
            ])
        r.pick_one("virtualRotationField", [
            (f.name, "boolean virtualRotation") for f in base_act_iface.fields_by_desc("Z", static=False)
        ])

    # taskOrientedStateClass & orientedStateClass (exclude (Task, Task)V overloads)
    tos_cands = []
    for m in oplus_task_view.methods:
        mm = re.match(r"^\(Lcom/android/systemui/shared/recents/model/Task;(L[^;]+;)\)V$", m.desc)
        if mm and not m.is_static and mm.group(1) != "Lcom/android/systemui/shared/recents/model/Task;":
            tos_cands.append((to_java(mm.group(1)), m.name))
    tos_java = r.pick_one("taskOrientedStateClass", [(j, f"bind param of {mn}") for j, mn in tos_cands])
    if tos_java:
        tos_ci = idx.get(tos_java)
        assert tos_ci
        r.pick_one("taskBindMethod", [(mn, f"(Task, {tos_java})V") for j, mn in tos_cands if j == tos_java])
        if base_act_iface:
            os_cands = [
                ci for ci in idx.subclasses.get(tos_ci.desc, [])
                if ci.methods_by_desc(f"(Landroid/content/Context;{base_act_iface.desc}Z)V", static=False)
            ]
            r.pick_one("orientedStateClass", unique_class(idx, os_cands))

    # MultiTriggerPanelView reset
    r.pick_one("panelResetMethod", [
        (m.name, "log reset()") for m in multi_trigger.methods_by_desc("()V", static=False)
        if any(s == "reset()" for s in m.strings)
    ])
    r.pick_one("panelAlreadyResetField", [
        (f.name, "boolean flag checked in reset()")
        for f in multi_trigger.fields_by_desc("Z", static=False)
        if f.name == "C"
    ])

    # Panel reset on recentsViewBaseClass (er7.L2) + StatefulActivity owner (t59.s1)
    r.pick_one("recentsViewResetMethod", [
        (m.name, "log reset(), isForceSkipSetCurrentTaskAtReset:")
        for m in rv_base.methods_by_desc("()V", static=False)
        if any("reset(), isForceSkipSetCurrentTaskAtReset:" in s for s in m.strings)
    ], optional=True)
    if rv_grand:
        r.pick_one("recentsViewActivityField", [
            (f.name, f"StatefulActivity field on {rv_grand.java}")
            for f in rv_grand.fields_by_desc("Lcom/android/launcher3/statemanager/StatefulActivity;", static=False)
        ], optional=True)
        if r.symbols.get("recentsViewActivityField"):
            r.set("recentsViewActivityOwnerClass", rv_grand.java, "super(recentsViewBaseClass)")

    # Deferred Home launch fields: logicBase Context (r) & GestureState (t -> c Intent),
    # swipeFinishZoomMethod (g1(zoomInfo, Runnable)V), and animListenerClass (s97 in createAnimateToHome).
    r.pick_one("logicContextField", [
        (f.name, "Context field on logicBase")
        for f in logic_base.fields_by_desc("Landroid/content/Context;", static=False)
    ], optional=True)
    # Identify GestureState from fallbackSwipeClass.M2/L2 body (reads gestureState.c Intent)
    gs_hits = []
    start_m_name = r.symbols.get("fallbackStartHomeMethod")
    if fb_ci and start_m_name:
        for m in fb_ci.methods_named(start_m_name):
            frefs = m.field_refs
            for i, (op, ref) in enumerate(frefs):
                pf = parse_field_ref(ref)
                if op == "iget-object" and pf and pf[0] == logic_base.desc:
                    if i + 1 < len(frefs):
                        npf = parse_field_ref(frefs[i + 1][1])
                        if npf and npf[0] == pf[2] and npf[2] == "Landroid/content/Intent;":
                            gs_hits.append((pf[1], to_java(pf[2]), npf[1]))
    uniq_gs = sorted(set(gs_hits))
    if len(uniq_gs) == 1:
        r.set("logicGestureStateField", uniq_gs[0][0], "GestureState field on logicBase")
        r.set("gestureStateClass", uniq_gs[0][1], "GestureState class read in startHome")
        r.set("gestureStateHomeIntentField", uniq_gs[0][2], "Intent field read in startHome")
    else:
        r.set("logicGestureStateField", None, f"candidates={uniq_gs}", optional=True)
        r.set("gestureStateClass", None, optional=True)
        r.set("gestureStateHomeIntentField", None, optional=True)

    gz_hits = []
    for m in swipe_handler.methods:
        mm = re.match(r"^\((L[^;]+;)Ljava/lang/Runnable;\)V$", m.desc)
        if mm and not m.is_static and m.name == "g1":
            gz_hits.append((m.name, to_java(mm.group(1))))
    if len(gz_hits) == 1:
        r.set("swipeFinishZoomMethod", gz_hits[0][0], f"({gz_hits[0][1]}, Runnable)V")
        r.set("zoomInfoClass", gz_hits[0][1], "param 0 of g1")
    else:
        r.set("swipeFinishZoomMethod", None, optional=True)
        r.set("zoomInfoClass", None, optional=True)

    # animListenerClass: instantiated inside createAnimateToHome (S0) with resetZoomWindowPackage() in onAnimationCancel
    anim_hits = []
    for m in swipe_handler.methods:
        if any("createAnimateToHome: isInSelected=" in s for s in m.strings):
            code = m.obj.get_code()
            if not code:
                continue
            for ins in code.get_bc().get_instructions():
                if ins.get_name() == "new-instance":
                    tdesc = ins.get_output().split(", ")[-1].strip()
                    tci = idx.get(tdesc)
                    if not tci:
                        continue
                    for cm in tci.methods_named("onAnimationCancel"):
                        if any("resetZoomWindowPackage" in ref for _, ref in cm.call_refs):
                            hfs = tci.fields_by_desc(swipe_handler.desc, static=False)
                            if len(hfs) == 1:
                                anim_hits.append((tci.java, hfs[0].name))
    uniq_al = sorted(set(anim_hits))
    if len(uniq_al) == 1:
        r.set("animListenerClass", uniq_al[0][0], "listener in createAnimateToHome calling resetZoomWindowPackage")
        r.set("animListenerHandlerField", uniq_al[0][1], "gesture.c field on animListenerClass")
    else:
        r.set("animListenerClass", None, f"candidates={uniq_al}", optional=True)
        r.set("animListenerHandlerField", None, optional=True)

    # ---- RecentsStackHook ----
    r.pick_one("stackConfigClass", unique_class(idx, shits["OplusStackRecentsConfig"]))
    if r.symbols.get("stackConfigClass"):
        scfg = idx.get(r.symbols["stackConfigClass"])
        assert scfg
        # capability check is ()Z static method returning boolean
        bool_ms = scfg.methods_by_desc("()Z", static=True)
        pick = [m for m in bool_ms if m.name == "c"] or bool_ms
        r.pick_one("stackCapabilityMethod", [(m.name, "static ()Z on stackConfig") for m in pick])

    # ---- RecentsHomeCardHook ----
    task_desc = "Lcom/android/systemui/shared/recents/model/Task;"
    split_desc = "Lcom/android/launcher3/util/SplitConfigurationOptions$SplitBounds;"
    tg_cands = [
        ci for ci in idx.classes.values()
        if ci.super_desc == "Ljava/lang/Object;"
        and len(ci.fields) == 4
        and len(ci.fields_by_desc(task_desc, static=False)) == 2
        and len(ci.fields_by_desc(split_desc, static=False)) == 1
        and len(ci.fields_by_desc("I", static=False)) == 1
    ]
    tg_java = r.pick_one("taskGroupClass", unique_class(idx, tg_cands))
    if tg_java:
        tg_ci = idx.get(tg_java)
        assert tg_ci
        tfields = [f.name for f in tg_ci.fields_by_desc(task_desc, static=False)]
        if len(tfields) == 2:
            r.set("taskGroupFirstField", tfields[0], "1st Task field")
            r.set("taskGroupSecondField", tfields[1], "2nd Task field")

    r.pick_one("fallbackHomeTaskField", [
        (f.name, "Task field on FallbackRecentsView")
        for f in fallback_rv.fields_by_desc(task_desc, static=False)
    ])
    rrt_cands = []
    for m in fallback_rv.methods:
        mm = re.match(r"^\(Landroid/animation/AnimatorSet;" + re.escape(end_target.desc) + r"\[L([^;]+;)\)V$", m.desc)
        if mm and not m.is_static:
            rrt_cands.append((to_java("L" + mm.group(1)), m.name))
    r.pick_one("recentsRemoteTargetClass", [(j, f"via FallbackRecentsView.{mn}") for j, mn in rrt_cands])
    r.pick_one("fallbackPrepareGestureEndMethod", [(mn, "prepareGestureEnd") for _, mn in rrt_cands])

    r.pick_one("fallbackShouldAddStubMethod", [
        (m.name, "([Task;)Z on FallbackRecentsView")
        for m in fallback_rv.methods_by_desc(f"([{task_desc})Z", static=False)
    ])
    bind_on_fb = fallback_rv.methods_by_desc("(Ljava/util/ArrayList;)V", static=False)
    bind_on_fb = [m for m in bind_on_fb if m.name == "N1"] or bind_on_fb
    bind_on_sup = [m for m in rv_base.methods_by_desc("(Ljava/util/ArrayList;)V", static=False) if m.name == "N1"]
    if bind_on_fb:
        r.pick_one("fallbackBindGroupsMethod", [(m.name, "declared on FallbackRecentsView") for m in bind_on_fb])
        r.bools["fallbackBindGroupsOnSuper"] = False
    else:
        r.pick_one("fallbackBindGroupsMethod", [(m.name, "declared on super") for m in bind_on_sup])
        r.bools["fallbackBindGroupsOnSuper"] = True

    if fallback_rv.methods_by_desc("()V", static=False) and any(m.name == "B2" for m in fallback_rv.methods_by_desc("()V", static=False)):
        r.set("recentsGestureEndMethod", "B2", "on FallbackRecentsView")
        r.bools["recentsGestureEndOnSuper"] = False
    elif any(m.name == "B2" for m in rv_base.methods_by_desc("()V", static=False)):
        r.set("recentsGestureEndMethod", "B2", "on super(FallbackRecentsView)")
        r.bools["recentsGestureEndOnSuper"] = True
    else:
        r.set("recentsGestureEndMethod", None, "B2()V not found")

    # gestureEndRecentsField: static GestureEndTarget field holding RECENTS
    for m in end_target.methods_named("<clinit>"):
        code = m.obj.get_code()
        if not code:
            continue
        last_str = None
        for ins in code.get_bc().get_instructions():
            if ins.get_name().startswith("const-string"):
                parts = ins.get_output().split(", ", 1)
                if len(parts) == 2:
                    last_str = parts[1].strip().strip("'\"")
            elif ins.get_name() == "sput-object" and last_str == "RECENTS":
                pf = parse_field_ref(ins.get_output().split(", ")[-1].strip())
                if pf:
                    r.set("gestureEndRecentsField", pf[1], "RECENTS enum field")
                    break

    # ---- RecentsLayoutPresetHook ----
    gm_ms = oplus_paged.methods_named("getLayoutEffectEngineManager")
    lm_java = r.pick_one("layoutManagerClass", [
        (to_java(m.desc[2:]), "return of getLayoutEffectEngineManager") for m in gm_ms
    ])
    if lm_java:
        lm_ci = idx.get(lm_java)
        assert lm_ci
        r.pick_one("layoutSetActivePresetMethod", [
            (m.name, f"({preset_enum.java})V")
            for m in lm_ci.methods_by_desc(f"({preset_enum.desc})V", static=False)
        ])
        preset_fields = [f.name for f in lm_ci.fields_by_desc(preset_enum.desc, static=False)]
        if len(preset_fields) >= 2:
            r.set("layoutActivePresetField", preset_fields[0], "1st ActivePreset field")
            r.set("layoutAppliedPresetField", preset_fields[1], "2nd ActivePreset field")
        r.pick_one("layoutRuntimeStateField", [
            (f.name, "RuntimeState field") for f in lm_ci.fields_by_desc(runtime_enum.desc, static=False)
        ])
        merge_cands = []
        for f in lm_ci.fields:
            if f.is_static or not f.desc.startswith("L") or f.desc in (preset_enum.desc, runtime_enum.desc):
                continue
            tci = idx.get(f.desc)
            if tci and len(tci.fields_by_desc(preset_enum.desc, static=False)) >= 1:
                merge_cands.append((f, tci))
        if len(merge_cands) == 1:
            mf, mci = merge_cands[0]
            r.set("layoutActiveMergeField", mf.name, f"field {mci.java}")
            r.set("layoutMergeClass", mci.java, "active merge descriptor class")
            pfs = mci.fields_by_desc(preset_enum.desc, static=False)
            if pfs:
                r.set("layoutMergeTargetField", pfs[-1].name if len(pfs) > 1 else pfs[0].name, "target ActivePreset field")

    # Enum fields STACK / IDLE
    for enum_ci, key, target_str in [
        (preset_enum, "layoutStackPresetField", "STACK"),
        (runtime_enum, "layoutIdleRuntimeField", "IDLE"),
    ]:
        hit = None
        for m in enum_ci.methods_named("<clinit>"):
            code = m.obj.get_code()
            if not code:
                continue
            last_str = None
            for ins in code.get_bc().get_instructions():
                if ins.get_name().startswith("const-string"):
                    parts = ins.get_output().split(", ", 1)
                    if len(parts) == 2:
                        last_str = parts[1].strip().strip("'\"")
                elif ins.get_name() == "sput-object" and last_str == target_str:
                    pf = parse_field_ref(ins.get_output().split(", ")[-1].strip())
                    if pf:
                        hit = pf[1]
                        break
        r.set(key, hit, f"'{target_str}' in <clinit>")

    # recentsStateControllerClass: has setState(Object)V + field of FallbackRecentsView
    rsc_cands = [
        ci for ci in idx.classes.values()
        if ci.fields_by_desc(fallback_rv.desc, static=False)
        and ci.methods_by_desc("(Ljava/lang/Object;)V", static=False)
        and any(m.name == "setState" for m in ci.methods_by_desc("(Ljava/lang/Object;)V", static=False))
    ]
    rsc_java = r.pick_one("recentsStateControllerClass", unique_class(idx, rsc_cands))
    if rsc_java:
        rsc_ci = idx.get(rsc_java)
        assert rsc_ci
        r.pick_one("layoutStateControllerViewField", [
            (f.name, "FallbackRecentsView field") for f in rsc_ci.fields_by_desc(fallback_rv.desc, static=False)
        ])

    # recentsStateClass: implements BaseState and defines static DEFAULT ('j') and HOME ('m')
    bs_desc = "Lcom/android/launcher3/statemanager/BaseState;"
    rs_cands = []
    for ci in idx.classes.values():
        if bs_desc not in ci.ifaces:
            continue
        if len(ci.fields_by_desc(ci.desc, static=True)) >= 2 and ci.field("j") and ci.field("m"):
            if ci.field("j").is_static and ci.field("m").is_static:
                rs_cands.append(ci)
    rs_java = r.pick_one("recentsStateClass", unique_class(idx, rs_cands))
    if rs_java:
        r.set("recentsStateDefaultField", "j", "static DEFAULT state")
        r.set("recentsStateHomeField", "m", "static HOME state")

    r.pick_one("layoutStackedSettingMethod", [
        (m.name, "static ()Z on stack_settings")
        for m in stack_settings.methods_by_desc("()Z", static=True)
        if m.name == "d"
    ])

    # ---- RecentsTaskScaleHook ----
    r.pick_one("taskViewResetMethod", [
        (m.name, "()V on OplusStackTaskView") for m in stack_tv.methods_by_desc("()V", static=False) if m.name == "A"
    ])
    for key, owner, fname, desc in [
        ("stackLaunchAnimField", stack_tv, "l2", "Z"),
        ("stackAdjacentAnimField", stack_tv, "m2", "Z"),
        ("stackPressedField", stack_tv, "i2", "Z"),
        ("oplusTaskLaunchAnimField", oplus_task_view, "r1", "Z"),
        ("oplusTaskAdjacentAnimField", oplus_task_view, "L1", "Z"),
    ]:
        f = owner.field(fname)
        r.set(key, f.name if f and f.desc == desc and not f.is_static else None,
              f"on {owner.java} (verify manually on OTA)", optional=(key == "stackPressedField"))

    tv_base = idx.get(oplus_task_view.super_desc)
    if tv_base:
        r.set("taskSnapshotScaleField", "J" if tv_base.field("J") and tv_base.field("J").desc == "F" else None, "float scale J")
        r.set("taskActivityField", "L" if tv_base.field("L") else None, "activity owner L")

    # ---- RecentsThumbnailHook ----
    th_base = idx.get(thumb_impl.super_desc)
    if th_base:
        for key, fname in [
            ("thumbOwnerField", "c"), ("thumbTaskField", "A"), ("thumbHelperField", "y"),
            ("thumbSkipFloatDrawField", "M"), ("thumbDataField", "B"),
        ]:
            f = th_base.field(fname)
            r.set(key, f.name if f else None, f"on {th_base.java}")
        r.set("thumbRefreshMethod", "i" if any(m.name == "i" and m.desc == "()V" for m in thumb_impl.methods) else None, "on OplusTaskThumbnailViewImpl")
        if th_base.field("B"):
            dt = idx.get(th_base.field("B").desc)
            if dt and dt.field("d"):
                r.set("thumbDataInsetsField", "d", f"Rect insets on {dt.java}")
        if th_base.field("y"):
            ht = idx.get(th_base.field("y").desc)
            if ht:
                r.set("thumbHelperMatrixField", "b" if ht.field("b") and ht.field("b").desc == "Landroid/graphics/Matrix;" else None, f"Matrix on {ht.java}")
                r.set("thumbHelperExtField", "c" if ht.field("c") else None, f"ext on {ht.java}")
                pos_ms = [m for m in ht.methods if "Landroid/graphics/Rect;" in m.desc and "Lcom/android/launcher3/DeviceProfile;" in m.desc and m.desc.endswith("IZ)V")]
                r.pick_one("thumbPositionMethod", [(m.name, m.desc) for m in pos_ms])
                if ht.field("c"):
                    ext = idx.get(ht.field("c").desc)
                    if ext and ext.methods_named("getIrregularPreviewHelper"):
                        clip_desc = ext.methods_named("getIrregularPreviewHelper")[0].desc[2:]
                        clip_ci = idx.get(clip_desc)
                        if clip_ci:
                            for key, fname in [("thumbClipTopField", "a"), ("thumbClipSideField", "b"), ("thumbClipScaleField", "c")]:
                                cf = clip_ci.field(fname)
                                r.set(key, cf.name if cf and cf.desc == "F" else None, f"float on {clip_ci.java}")

    return r


def parse_java_table(java_path: str, version_label: str) -> Tuple[Dict[str, Optional[str]], Dict[str, bool], bool]:
    """Extracts expected key->value mappings from LauncherSymbols.java.

    Returns (vals, bools, version_method_found). Builtin tables are self-contained
    (every declared field explicitly assigned); if a legacy baseBuilder is present and
    build<ver> is missing (pre-generation check), baseBuilder alone is returned with
    version_method_found=False.
    """
    text = open(java_path, encoding="utf-8").read()
    # baseBuilder is optional: builtin tables are self-contained (every field explicitly assigned),
    # while old files with baseBuilder are still parsed for backward compatibility.
    base_m = re.search(r"private static Builder baseBuilder\([^)]*\)\s*\{(.*?)\n\s*return b;\s*\}", text, re.S)
    fn_name = "build" + version_label.replace(".", "")
    ver_m = re.search(rf"private static LauncherSymbols {fn_name}\(\)\s*\{{(.*?)\n\s*return new LauncherSymbols\(b\);\s*\}}", text, re.S)
    vals: Dict[str, Optional[str]] = {}
    bools: Dict[str, bool] = {}
    blocks = []
    if base_m and ver_m:
        blocks.append(base_m.group(1))
    if ver_m:
        blocks.append(ver_m.group(1))
    elif base_m:
        blocks.append(base_m.group(1))
    for block in blocks:
        for m in re.finditer(r'b\.(\w+)\s*=\s*"([^"]*)"\s*;', block):
            vals[m.group(1)] = m.group(2)
        for m in re.finditer(r'b\.(\w+)\s*=\s*null\s*;', block):
            vals[m.group(1)] = None
        for m in re.finditer(r'b\.(\w+)\s*=\s*(true|false)\s*;', block):
            bools[m.group(1)] = (m.group(2) == "true")
    return vals, bools, ver_m is not None


def parse_declared_symbol_fields(java_path: str) -> List[str]:
    """All non-static `final String` symbol fields declared on LauncherSymbols (excluding versionLabel)."""
    text = open(java_path, encoding="utf-8").read()
    main_part = text.split("private static final class Builder")[0]
    fields = set(re.findall(r"^\s*final String (\w+);", main_part, re.M))
    fields.discard("versionLabel")
    return sorted(fields)


def emit_java_builder(report: Report, version_label: str, version_code: str,
                      base_vals: Dict[str, Optional[str]],
                      declared_fields: Optional[List[str]] = None) -> str:
    """Emit a self-contained version builder.

    Emits a self-contained Builder(...) method: every probed symbol and every declared
    String field is written explicitly, including null, so a newly pasted build method
    has zero hidden default values from another launcher version.
    """
    fn = "build" + version_label.replace(".", "")
    const_name = "V" + version_label.replace(".", "_")
    lines = [
        f"    static final long {const_name} = {version_code}L;",
        f"    private static LauncherSymbols {fn}() {{",
        f'        Builder b = new Builder({const_name}, "{version_label}");',
        "        // Self-contained table: every symbol field assigned explicitly (no cross-version inheritance).",
    ]
    emitted = set()
    # Prefer declared field order so emitted method mirrors LauncherSymbols declaration order.
    order = [k for k in (declared_fields or []) if k in report.symbols] + sorted(
        k for k in report.symbols if not declared_fields or k not in declared_fields)
    for k in order:
        val = report.symbols[k]
        if val is None:
            lines.append(f"        b.{k} = null;")
        else:
            lines.append(f'        b.{k} = "{val}";')
        emitted.add(k)
    if declared_fields:
        for k in declared_fields:
            if k not in emitted:
                lines.append(f"        b.{k} = null; // unprobed by script; explicit null (not inherited)")
                emitted.add(k)
    for k in sorted(report.bools):
        lines.append(f"        b.{k} = {'true' if report.bools[k] else 'false'};")
    lines.append("        return new LauncherSymbols(b);")
    lines.append("    }")
    return "\n".join(lines)


def main() -> int:
    ap = argparse.ArgumentParser(description="Resolve OplusLauncher R8 symbols for LauncherSymbols.java")
    ap.add_argument("--apk", help="Path to OplusLauncher.apk")
    ap.add_argument("--dex-dir", help="Directory containing classes*.dex")
    ap.add_argument("--verify", help="Path to LauncherSymbols.java to verify against")
    ap.add_argument("--version", default="17.6.4", help="Table version label in LauncherSymbols.java (e.g. 17.6.4)")
    ap.add_argument("--version-code", default="0", help="Numeric versionCode used by --emit-java")
    ap.add_argument("--emit-java", action="store_true", help="Print a LauncherSymbols.java builder method")
    ap.add_argument("--json", help="Optional path to write full JSON report")
    args = ap.parse_args()

    idx = DexIndex(args.apk, args.dex_dir)
    print(f"Loaded {len(idx.classes)} classes in {idx.load_seconds:.2f}s")
    report = resolve_all(idx)

    ok = sum(1 for s in report.status.values() if s == "OK")
    opt = sum(1 for s in report.status.values() if s == "OPTIONAL")
    bad = [(k, s, report.notes.get(k, "")) for k, s in sorted(report.status.items()) if s in ("MISSING", "AMBIGUOUS")]
    print(f"Resolved: OK={ok}, OPTIONAL_NULL={opt}, ISSUES={len(bad)}")
    for k, s, note in bad:
        print(f"  [{s}] {k}: {note}")

    if report.candidates:
        print("\nUnmapped / optional candidates for manual device check:")
        for k, v in sorted(report.candidates.items()):
            print(f"  {k} -> {v}")

    default_java = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                                "src", "main", "java", "io", "github", "c17hometoolkit", "LauncherSymbols.java")
    java_path_for_fields = args.verify if args.verify else (default_java if os.path.isfile(default_java) else None)
    declared_fields = parse_declared_symbol_fields(java_path_for_fields) if java_path_for_fields else []
    if args.emit_java and not declared_fields:
        print("WARNING: LauncherSymbols.java not found for field list; --emit-java only covers probed fields.")

    if args.json:
        with open(args.json, "w", encoding="utf-8") as fh:
            json.dump({
                "symbols": report.symbols,
                "bools": report.bools,
                "status": report.status,
                "notes": report.notes,
                "candidates": report.candidates,
                "declared_symbol_fields": declared_fields,
                "unprobed_declared_fields": sorted(set(declared_fields) - set(report.symbols)),
            }, fh, indent=2, ensure_ascii=False)
        print(f"Wrote JSON report to {args.json}")

    if args.emit_java:
        print("\n" + emit_java_builder(report, args.version, args.version_code, {}, declared_fields))

    if args.verify:
        expected_vals, expected_bools, table_found = parse_java_table(args.verify, args.version)
        if not table_found:
            print(f"\nVerify note: build method for {args.version} not present in Java table yet; "
                  "only reporting probe output vs baseBuilder without failing on unwritten fields.")
            return 0 if not bad else 1
        mismatches = []
        unverified_non_null = []
        unprobed_null = []
        string_checked = 0
        null_pairs = 0
        bool_checked = 0
        for k, exp in sorted(expected_vals.items()):
            if k not in report.symbols:
                if exp is not None:
                    mismatches.append((k, exp, "<not probed>"))
                continue
            got = report.symbols[k]
            string_checked += 1
            if got != exp:
                mismatches.append((k, exp, got))
            elif got is None:
                null_pairs += 1
        for k, exp in sorted(expected_bools.items()):
            if k in report.bools:
                bool_checked += 1
                if report.bools[k] != exp:
                    mismatches.append((k, exp, report.bools[k]))
        for k in declared_fields:
            if k in report.symbols:
                continue
            # Java default for an unassigned Builder String field is null; table value is None either way.
            table_val = expected_vals.get(k)
            if table_val is None:
                unprobed_null.append(k)
            else:
                unverified_non_null.append((k, table_val))
        print(f"\nVerify against {args.version}: "
              f"string_probed={string_checked} (null_pairs={null_pairs}), "
              f"bools_checked={bool_checked}, "
              f"unprobed_null={len(unprobed_null)}, "
              f"unverified_non_null={len(unverified_non_null)}, "
              f"mismatches={len(mismatches)}")
        if unprobed_null:
            print("  Unprobed fields (null in both Java table and probe set; not verified by script):")
            for k in unprobed_null:
                print(f"    {k}")
        for k, exp, got in mismatches:
            print(f"  [MISMATCH] {k}: table={exp!r} vs probed={got!r}")
        for k, val in unverified_non_null:
            print(f"  [UNVERIFIED_NON_NULL] {k}: Java table sets '{val}' but script has no probe for this field")
        if mismatches or unverified_non_null or bad:
            return 1
    elif bad:
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
