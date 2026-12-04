# Touch gestures in the web UI

Gestures live in the web app, not in Kotlin: the same code works in the app, in a phone
browser and on a touch laptop, and it is unit-tested in Node. Split the code in two:
a pure module (axis, thresholds, decisions; no DOM, no React) and the hooks that wire it.

## Map the gestures to each view

Ask what the owner does most on each screen on the phone, then give it a gesture that runs
**the row menu's own item** (found by key), so the lock, the toast and the undo come for free:

| View | Gesture | Action |
|---|---|---|
| Any list row (mail, chat, activity) | swipe right | read / unread |
| Any list row | swipe left | done / undone (leaves the "to answer" list) |
| Any list at its top | pull down | refresh (same as the refresh button) |
| Reader (an open mail) | swipe sideways | next / previous item of the list (like `j` / `k`) |
| Calendar | swipe sideways | next / previous day or week (like the arrow keys) |
| Any row | long press | the row menu (keep it) |

Left as proposals in the reference build: swipe a chat message to reply quoting it, swipe
between bottom tabs (conflicts with row swipes; try behind a setting).

## Row swipe (`useRowSwipe`)

- One delegated pointer handler per list; rows carry `data-swipe-id`. **Touch and pen only**:
  `pointerType === 'mouse'` keeps clicks and the desktop drag-to-reorder.
- Decide the axis after 10 px: horizontal only when `|dx| > 1.5 |dy|`, else drop the
  gesture and let the list scroll. Ignore gestures that start in inputs, dialogs or menus,
  over something that scrolls sideways, after the long-press delay (the menu is opening) or
  with a menu open.
- **Do not call `setPointerCapture`.** A touch pointer is captured implicitly by the element
  it went down on; its moves still reach that row's own handlers (the long-press timer
  cancels on movement) and bubble to the list. An explicit capture on the row hid them and
  the menu opened during slow swipes.
- Arm at `min(120, max(56, 30 % of the row))`; past the arm show the coloured background with
  the action's short label (`"Marcar como leído"` -> `"Leído"`) and vibrate 10 ms
  (`navigator.vibrate`; the Android app needs the `VIBRATE` permission). A direction without
  an action gives a little and springs back.
- On release run the action if armed, animate back, and swallow **the next click on that
  row only**, for ~400 ms (a global swallow ate the next tap on another row).
- **Return a callback ref** (`useState` setter as the ref, the effect keyed on the node).
  On phones the list unmounts while an item is open; listeners bound once through
  `useRef` stayed on the old node and swipes died after the first visit. If the list also
  needs its own ref, merge them in a `useCallback`.

## CSS

```css
[data-swipe-id] { position: relative; touch-action: pan-y; }
/* transform only while a swipe runs: no permanent stacking context */
[data-swipe-id].is-swiping > *, [data-swipe-id].is-settling > * {
  transform: translateX(var(--swipe-x, 0px)); background: var(--surface);
}
[data-swipe-id].is-settling > * { transition: transform 180ms ease-out; }
[data-swipe-id].is-swiping::before, [data-swipe-id].is-settling::before {
  content: attr(data-swipe-label); position: absolute; inset: 0;
  display: flex; align-items: center; padding: 0 20px; pointer-events: none;
}
```

Use `::before` (painted under the transformed children), set the direction, label, tone and
armed state as `data-*` attributes from the handler (no React state per frame), and give the
moving children an opaque background.

## Pull to refresh (`usePullToRefresh`)

Use **touch events** (passive), not pointer events: with `touch-action: pan-y` the browser
claims vertical pans and fires `pointercancel`. Start only when the touch begins inside a
list's scroll container that is at `scrollTop === 0`; follow the finger at half speed with
resistance, arm at ~72 px, refresh on `touchend` (never on `touchcancel`). Show a pill under
the header that follows the finger.

## Page swipes (`usePageSwipe`)

Also touch events, also a callback ref. Decide on `touchend` with a minimum of
`max(64 px, 20 % of the width)` and the 1.5 ratio. **Record every sideways scroller under
the finger with its `scrollLeft` at `touchstart`**; at the end, the swipe belongs to a
scroller that moved during the touch or that could scroll that way from where it started.
(Checking only at the end let a wide table dragged to its edge open the next item.) Skip
when text is selected or the touch began on a swipeable row.

## Compact phone layout

Gestures free space; also check what eats it. In the reference build the filters took half
the phone screen: quick filters wrapping to two lines, client chips on a third, a three-line
note. Fix: one horizontally scrolling row (`display: contents` on both chip groups inside a
flex wrapper), 32 px chips, and the note folded to one line that opens on a tap (a real
`button` with `aria-expanded`).

## Testing

- Unit-test the pure module: axis, arm distance, resistance, which action a direction takes,
  short labels, disabled menu items, page step, scroller rule, long-press and click guards.
- Look at it: a phone-size headless Chrome (device emulation, `mobile: true`) on a mock
  server, then inject gestures from the page:
  - row swipe: `new PointerEvent('pointerdown'|'pointermove'|'pointerup', {pointerType: 'touch',
    isPrimary: true, pointerId, clientX, clientY, bubbles: true})` dispatched **on the row's
    child** (where a real finger lands); screenshot mid-swipe and after the release;
  - pull and page swipes: `new TouchEvent('touchstart'|'touchmove'|'touchend', {touches:
    [new Touch({identifier, target, clientX, clientY})], changedTouches: [...]})`;
  - to fake the app, override the user agent (`Emulation.setUserAgentOverride`) with the
    app's suffix.
- Re-test after opening an item and coming back (the remount bug), with a slow swipe (the
  long-press bug), and with a wide table in the reader.
