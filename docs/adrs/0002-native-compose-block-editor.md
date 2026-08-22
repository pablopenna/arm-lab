# 2. Native Compose block editor (Blockly-in-WebView removed)

Date: 2026-08-22

## Status

Accepted. Supersedes the "Blockly in a WebView" design in PLAN.md task #6.

## Context

PLAN.md specified the visual block editor as **locally-bundled Blockly in a
WebView**, on the reasoning that Blockly supplies block rendering, drag-and-drop,
serialization, undo and zoom for free, and that reimplementing that is expensive.

That version was built and worked: Blockly 10.4.3 vendored offline into
`assets/blockly/`, custom arch-aware blocks, a one-way `Blockly.Generator('ARM')`,
a `@JavascriptInterface` bridge, and a graceful-degradation path for WebViews too
old to parse Blockly. It ran end-to-end on a REDMI Note 15 Pro (Android 16).

Bringing it up on real hardware exposed what the arrangement actually costs. Two
bugs blocked it, and neither was reachable from a host test harness:

1. `report('onReady')` called the bridge as `onReady(undefined)`. Android matches
   injected methods by **argument count**, so a one-argument call against a
   zero-parameter Java method is silently dropped — no exception, no console
   output. The page initialised correctly and simply never signalled readiness.
2. The `WebView` was created without `LayoutParams`, so it wrapped its content
   against a zero-height viewport (`div=362x0`). Blockly injected correctly and
   rendered 0px tall.

Both are integration defects in the seam between Kotlin and JS, not logic errors.
The seam is the cost, and it is not paid once.

Two further points emerged:

- The **old-WebView fallback is a requirement we cannot verify.** minSdk 24 makes
  ancient WebViews plausible, but no available device has one, so the fallback is
  untestable and is dead code everywhere it isn't needed.
- Our block language is far narrower than Blockly assumes. A program is one flat
  list of statements inside `_start`, with a single operand slot on `add`/`sub`
  and `cmp`. There is no expression nesting and no block-bodied control flow, so
  what is actually needed is a reorderable list with inline fields — not a
  block-graph editor.

A native Compose implementation was prototyped for comparison. Both were measured
at **574 lines of our own code**; the native version additionally removes ~1 MB of
vendored assets, an Apache-2.0 attribution, the JS bridge, and the fallback path.
Its generator is pure Kotlin, so it is covered by ordinary JVM unit tests rather
than a jsdom harness outside Gradle, and it inherits the app's Material3 theme
instead of rendering a white panel inside a dark app.

## Decision

Build the block editor natively in Compose, and delete the Blockly implementation
along with its vendored library.

- `engine/BlockProgram.kt` — block model + one-way generator, pure Kotlin.
- `ui/BlockEditor.kt` — the editor: long-press drag to reorder, arch-aware
  register dropdowns, inline immediates/labels, register ⇄ immediate operand slot.

The block set stays deliberately narrow. If it ever grows real nesting — macros,
block-bodied loops — this decision should be revisited, because that is where
Blockly's machinery starts to pay for itself.

## Consequences

- No WebView on the block path, so no bridge, no vendored library, no
  old-WebView fallback, and no dependency on the device's Chromium version.
- Block mode is available on every device the app installs on.
- The generator is unit-testable: `BlockProgramTest` pins its output against the
  seeded text examples for both arches.
- We own what Blockly gave for free. The prototype has drag-to-reorder but **no
  zoom/pan and no undo**, and its reorder assumes uniform row height. These are
  the follow-ups if the editor grows.
- Blocks remain one-way (no asm→blocks parser), unchanged from the original plan.
