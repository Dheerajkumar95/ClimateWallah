# Website speed, labels and contrast

Based on PR #49. No address, API request, stored record or text changed. Nothing is deployed. It carries out step 0 of the [microfrontend plan](../phase03/microfrontends.md).

## Speed

| First visit, gzip | Before | After |
|---|---|---|
| JavaScript before the page can start | 361.7 kB | 171.8 kB |
| CSS | 42.0 kB | 41.9 kB |
| All files of the home page, phone | 1,129 kB | 215 kB |
| All files of the home page, desktop | 1,129 kB | 302 kB |

| Largest content visible, seconds | Before | After |
|---|---|---|
| Home page, phone at 1.6 Mbit/s with a 4 times slower processor | 3.46 | 1.74 |
| Sign-in page, same phone | 4.42 | 2.52 |
| Home page, desktop at 10 Mbit/s | 1.26 | 0.53 |

Middle of three runs on a local server that compresses text files. Web fonts and remote pictures were blocked in both cases, so real visits take longer. The live server was not measured.

What changed:

* Administrator, portal and workspace code loads when its address opens. Before, every visitor of the public site downloaded it.
* The eleven service icons of the delivered content come with the page. The complete icon set (139 kB) loads only if an administrator enters another icon name. Every icon name still works.
* Home page pictures are WebP. Phones do not download the large hero pictures, because they never show them. Cards below the first screen load their picture when needed. The old PNG files stay at their addresses.
* The page requests its web fonts once, directly from `index.html`, instead of twice and partly after the CSS.
* An unused data library is no longer started.
* `theme/styles.ts` lists every global stylesheet in its former order. Loading a style on demand would change which rule wins.

`deploy/nginx-climatewallah.conf` does not ask for compression of JavaScript and CSS. If the server has no such setting elsewhere, adding it is the largest remaining gain. That is server work and not part of this change.

## Accessibility

axe-core 4.10.3, WCAG 2.0 and 2.1 A and AA rules, on real seeded pages: 25 public and sign-in addresses with their details, every page of client, reviewer, auditor and super administrator at two sizes, and the project, team, energy and finance journeys with their dialogs.

| Rule | Before | After |
|---|---|---|
| Fields and choices without a name | Public forms, registration, project form, website administration, final points | None |
| Icon buttons without a name | Tables and lists of the website administration | None |
| Low text contrast | Small gray text, step numbers, short messages, some status words | One, see below |
| Scrolling areas out of reach of the keyboard | Earnings, billing, audit log, project timeline | None |

* A click on a label now moves to its field. Errors of the contact and booking forms are tied to their field.
* Visible changes are limited to color: gray text of the public site is slightly darker, the pale step numbers and the "404" are a darker green, short messages and three status colors are slightly darker, and dark buttons of the public site keep dark text when they turn green under the pointer.
* The faint "RESILIENT EARTH" wordmark at the end of the site stays. A brand name has no contrast requirement. Screen readers now skip it.

Automated rules find only part of the problems. No screen reader was used.

## Checks

* Old and new build side by side with `backend/java/browser/main.py --second-build`: 283 steps of the public site, client, reviewer, auditor and administrator pages, and the project journeys. Texts, requests, stored records and pictures are equal, except the names of fields and buttons and the color of the "404".
* `tests/budget.cjs` fails when the first download grows over 185 kB JavaScript or 45 kB CSS.
* `tests/accessibility.cjs` checks 23 public and sign-in addresses at two sizes in CI and accepts only the wordmark.
