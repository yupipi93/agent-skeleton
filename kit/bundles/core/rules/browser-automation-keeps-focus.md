---
description: A browser an agent drives never takes the focus or moves the person to another desktop - launch without a window, tabs in the background.
apply: always
---

# An automated browser never takes the focus

On macOS a Chrome that activates itself pulls the person to the desktop its window is on,
in the middle of their work. This applies to every tool or one-off script that drives a
browser, new or existing.

1. **No window needed** (screenshots, PDFs, pages without a sign-in): headless, through
   `chrome.sh` (rule `headless-chrome-cleanup`).
2. **A real window** (a signed-in profile): launch Chrome with `--no-startup-window` on
   macOS, attach over CDP and open the tab in the background:

   ```python
   session = context.browser.new_browser_cdp_session()
   with context.expect_page() as opened:
       session.send("Target.createTarget", {"url": "about:blank", "background": True})
   page = opened.value
   ```

   Going to a page, typing, clicking and screenshots work the same in that tab.
3. **Never** call `context.new_page()`, `page.bring_to_front()`, `Target.activateTarget` or
   `PUT /json/new` on a headed Chrome: each one activates it. So do a launch without that
   flag, `open -a` and `open -g`.
4. **Only a step the person must do** (sign-in, second factor, a page they asked to see)
   may come to the front.

5. **Leave the last tab open** (blank) while Chrome keeps running: with no window it unloads
   the profile and the next attach fails.

Known exception: a window the site itself opens (`target=_blank`, `window.open`) takes the
focus. Go to its URL in the background tab when you can.

Working code: `connect` and `background_page` in `tools/jsm-portal-requests/jpr/chrome.py`.
