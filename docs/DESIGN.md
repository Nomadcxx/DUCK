# DUCK design

First mockups: `design/DUCK-screens.png`, source `design/mockups.html`. Titles, posters and numbers are made up, and the app has moved on since.

## Kept from NZBduck
Obsidian and Daylight themes, orange for actions, the duck, rounded tonal surfaces, status colours, Inter.

## Changed for the phone
- One track per item: download (blue), unpack (violet), library (green). Red marks the step that failed. The words underneath always say the same thing, so colour is never the only signal.
- Clean title and episode in lists. The raw release name appears only on the item page.
- Row controls move into a sheet. Hold a row for the sheet; tap it for the item page, which has the same controls behind a menu, so nothing depends on discovering the hold.
- Gold is only for "needs you". It is never a progress colour.
- Things that need you sit above everything else, with the fix as a button.
- Usenet (NZBduck) and Torrents (qBittorrent) each have their own first-class tab.
- Monospace only for release names and logs.
- No bar at the top: covers and figures start under the clock. Add is a pill in the middle of the tab bar and offers everything that can be added, with the likeliest marked.

## Rules
- Four tabs around Add: Home, Usenet, Torrents, Settings. Library opens from its row on Home. No side drawer.
- Touch targets at least 48dp. Text follows the phone's font size. Both themes meet AA contrast.
- Lost connection: keep the last known list, say when it was read, disable actions that need the server.
- Deleting asks first and says whether files go too. Pause and priority act at once and offer Undo.
- Motion only shows change: a step filling, a row moving to Activity. Off when the phone asks for less motion.

## Material 3 and brands
- Every Material colour role is set from NZBduck's palette; small red, orange and green text has its own darker shade in light so it stays readable.
- NZBduck's colours ring the Add pill and turn only while something downloads. The banner's cover lights the top of Home.
- Widgets are see-through glass with a light edge. Android gives widgets no blur, so how see-through they are is a setting.
- Marks and wordmarks come from each project's official files. Sonarr and qBittorrent publish no wordmark, so their names are set in type. TMDB's logo and notice are required by its terms.
- A title's page has its own picture behind the top, faded so text keeps its contrast.
- Pictures that differ by theme are chosen from DUCK's theme, never the phone's.
