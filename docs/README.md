# docs

Public site and the repo copy of the same facts. The site is [https://w0rxbend.github.io/chillmate/](https://w0rxbend.github.io/chillmate/).

The HTML files are what GitHub Pages serves. Markdown under `users/` and `developers/` is the same material for people reading the repo. No generator turns the Markdown into the HTML. See [`developers/decisions/0001-github-pages.md`](developers/decisions/0001-github-pages.md).

| Path | What it is |
| --- | --- |
| [`index.html`](index.html) | Home: what the hub does |
| [`software.html`](software.html) | Software overview and the setup guide |
| [`use.html`](use.html) | How to flash and how to read sensors |
| [`deploy.html`](deploy.html) | How to start the API |
| [`develop.html`](develop.html) | How to build each part |
| [`device.html`](device.html) | Case preview and nominal size |
| [`users/`](users/README.md) | Repo copy of the user pages |
| [`developers/`](developers/README.md) | Repo copy of the developer pages |
| [`assets/`](assets/README.md) | CSS, font, and CAD previews |

Design notes for the API stay in [`../platform/docs/`](../platform/docs/README.md). Each Mill module has its own README under [`../platform/`](../platform/README.md).
