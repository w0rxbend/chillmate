# ADR 0001: Publish static HTML from docs

## Status

Accepted.

## Date

2026-12-04.

## Context

The root README does not tell a newcomer how to flash, how to open the panel, how to create a hub, or how the API is bound. Firmware, CAD, and platform already have their own docs. The public site has to stay plain and has to match the code. A generator would add a toolchain this repo does not want for these pages.

The case is a design proposal. It is not printed. Hardware dimensions are not measured.

## Decision

Publish hand-written static HTML in `docs/`. GitHub Actions uploads that directory. The deploy contract is the `docs` directory itself, and the visual design is custom. No Jekyll and no docs framework.

One CSS file, `docs/assets/site.css`. An empty `docs/.nojekyll` so Pages does not run Jekyll. No MkDocs, Docusaurus, npm, or docs build. Markdown under `docs/users` and `docs/developers` is the repo copy of the same facts. It is not input to a site renderer.

## Alternatives Considered

### Jekyll

Jekyll is the GitHub Pages default. Rejected. The pages are a fixed set of HTML files. A Markdown processor would hide the `.nojekyll` choice and can ignore files or rewrite links. The deploy contract is the `docs` directory itself, and the visual design is custom.

### MkDocs

Rejected. It needs a Python build and a theme. The upload is the `docs` directory as it sits in git.

### Docusaurus

Rejected. It needs Node and a build. The same reason.

### A single root README and no site

Rejected. The flash steps, the panel, the scrape call, and the case limits are too much for that page, and the page would mix three audiences.

## Consequences

There is no docs search, no version switch, and no link checker in a build. HTML and Markdown can drift. The writer keeps them aligned by hand. Actions must upload `docs` and must not run a site generator. The workflow file is outside this page. Preview pictures stay out of git. The site must not claim the case is printed or that a dimension was measured.
