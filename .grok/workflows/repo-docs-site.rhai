let meta = #{
    name: "repo-docs-site",
    description: "Write chillmate user and developer docs, a static microsite, device renders, and a GitHub Pages workflow",
    when_to_use: "Document the chillmate repo and publish docs/ as GitHub Pages. Does not change firmware, CAD, or platform source.",
    phases: [
        #{ title: "Survey", detail: "Read the tree before writing" },
        #{ title: "Outline", detail: "Lock the map and the facts" },
        #{ title: "Renders", detail: "Copy real CAD previews" },
        #{ title: "Write", detail: "User docs, developer docs, READMEs, site, Actions" },
        #{ title: "Critique", detail: "Facts, design, and the workflow" },
        #{ title: "Repair", detail: "Fix only confirmed problems" },
        #{ title: "Confirm", detail: "Re-read the published files" },
    ],
};

fn trimmed(s) {
    if type_of(s) == "string" {
        s.trim();
        s
    } else {
        ""
    }
}

fn as_text(v) {
    if type_of(v) == "string" {
        return trimmed(v);
    }
    if v == () {
        return "";
    }
    v.to_string()
}

let root = "/home/worxbend/Projects/chillmate";
if args != () {
    if args.root != () {
        root = as_text(args.root);
    }
}

let note_schema = #{
    "type": "object",
    "required": ["summary"],
    "properties": #{
        "summary": #{ "type": "string" },
    },
};
let finding_schema = #{
    "type": "object",
    "required": ["findings"],
    "properties": #{
        "findings": #{
            "type": "array",
            "maxItems": 12,
            "items": #{
                "type": "object",
                "required": ["file", "claim", "evidence"],
                "properties": #{
                    "file": #{ "type": "string" },
                    "claim": #{ "type": "string" },
                    "evidence": #{ "type": "string" },
                },
            },
        },
    },
};

let rules = "";
rules += "Repo root: " + root + ". ";
rules += "Read files with tools before you assert a command, a port, a size, or a route. ";
rules += "Do not edit firmware sources, cad sources or tests, platform Scala, platform/build.mill, platform/compose.yaml, platform/sql, or platform/docs. ";
rules += "Do not commit, push, open a pull request, start Docker, or start the platform server. ";
rules += "Do not invent a login, a chart, an ETag, or a schedule resource. ";
rules += "The case is a design proposal. It is not printed. Hardware dimensions are not measured. Say that. ";
rules += "The live API binds loopback with no auth. A scrape is POST /v1/hubs/{hub}:scrape only. HubScrapeLoop is not started. GET /uni/router.yaml is 404. ";
rules += "Public prose is plain sentences. Next action first. Numbered steps. No emoji. No marketing fluff. ";

phase("Survey");
let survey_jobs = [];
survey_jobs.push(#{
    prompt: rules + "Survey the CAD. Read cad/README.md and cad/src/chillmate_case/parameters.py far enough to quote the nominal puck size, base thickness, and screw callout from the file, not from memory. List the preview files under cad/artifacts/previews/ that exist, with paths. Note whether validate is known to fail a gate, and which file says so. summary is facts with paths. Under 700 words.",
    label: "survey:cad",
    capability_mode: "read-only",
    output_schema: note_schema,
});
survey_jobs.push(#{
    prompt: rules + "Survey the firmware. Read firmware/README.md, firmware/platformio.ini, and the metrics route in firmware/src. Record how to flash, the /metrics path, the content type, and that there is no auth on /metrics. Quote the sensor families only if the source names them. summary under 700 words.",
    label: "survey:firmware",
    capability_mode: "read-only",
    output_schema: note_schema,
});
survey_jobs.push(#{
    prompt: rules + "Survey the platform process. Read platform/api/src/com/worxbend/chillmate/platform/Main.scala, PlatformServer.start, compose.yaml, sql/schema.sql, and the mill launcher header. Record the listen default, required env, the database env names, the exact mill test command from platform/docs/PLAN.md if present, and that the server does not start HubScrapeLoop. Record dashUni and dashGlyphora run commands from build.mill module names. summary under 800 words.",
    label: "survey:platform",
    capability_mode: "read-only",
    output_schema: note_schema,
});
survey_jobs.push(#{
    prompt: rules + "Survey the existing public words. Read README.md, firmware/README.md, cad/README.md, and platform/web/index.html plus platform/web/src/com/worxbend/chillmate/platform/panel/PanelApp.scala enough to say what the web panel shows. List what a newcomer cannot do from the root README today. summary under 600 words.",
    label: "survey:words",
    capability_mode: "read-only",
    output_schema: note_schema,
});
let surveys = parallel(survey_jobs);

let notes = "";
let labels = ["cad", "firmware", "platform", "words"];
let si = 0;
for s in surveys {
    let bit = labels[si] + ": no note";
    if s != () && s.success && s.output.summary != () {
        bit = labels[si] + ": " + as_text(s.output.summary);
    }
    notes += bit + "\n\n";
    si += 1;
}
log("survey notes collected");

phase("Outline");
let outline_prompt = rules;
outline_prompt += "Write /tmp/chillmate-docs-outline.md. It is a file plan, not the site. ";
outline_prompt += "Pages to create, and no others: ";
outline_prompt += "README.md update; docs/index.html; docs/use.html; docs/deploy.html; docs/develop.html; docs/device.html; docs/assets/site.css; docs/.nojekyll; ";
outline_prompt += "docs/users/use.md; docs/users/deploy.md; docs/developers/architecture.md; docs/developers/build.md; docs/developers/decisions/0001-github-pages.md. ";
outline_prompt += "The site is static HTML and one CSS file. No Jekyll, MkDocs, Docusaurus, npm, or build step. GitHub Actions will upload the docs directory. ";
outline_prompt += "Use these survey notes only as leads. Re-open a file before you treat a number as final. Notes:\n";
outline_prompt += notes;
let outline = agent(outline_prompt, #{
    label: "outline",
    capability_mode: "all",
    output_schema: note_schema,
});
let outline_text = "outline missing";
if outline != () && outline.success && outline.output.summary != () {
    outline_text = as_text(outline.output.summary);
}
log(outline_text);

phase("Renders");
let render_prompt = rules;
render_prompt += "Copy real CAD previews into " + root + "/docs/assets/renders/. ";
render_prompt += "Sources, if the files exist: cad/artifacts/previews/preview_front.png, preview_back.png, preview_open.png, view_isometric.svg, view_exploded.svg, section_middle.svg. ";
render_prompt += "Keep the same file names. Write docs/assets/renders/SOURCE.md listing each copied path and stating these are CAD previews, not photographs, and the case is not printed. ";
render_prompt += "Do not generate images. Do not draw a new enclosure. ";
render_prompt += "If a listed png is missing, from the cad directory run once: uv run --frozen chillmate-case preview. Then copy. If that command fails, stop and say which file is missing. Do not substitute. ";
let renders = agent(render_prompt, #{
    label: "renders",
    capability_mode: "all",
    output_schema: note_schema,
});
let render_text = "renders missing";
if renders != () && renders.success && renders.output.summary != () {
    render_text = as_text(renders.output.summary);
}
log(render_text);

phase("Write");
let user_prompt = rules;
user_prompt += "Write " + root + "/docs/users/use.md and " + root + "/docs/users/deploy.md. ";
user_prompt += "use.md: what the hub does, how to flash from firmware/README.md, how to open /metrics, how to read the two TUIs and the web panel. ";
user_prompt += "Commands from the files you open. TUI launch, from platform/: ./mill -j 1 dashUni.run and ./mill -j 1 dashGlyphora.run. Empty args use http://127.0.0.1:8080. q quits. r reloads. They call GET /v1 only. ";
user_prompt += "deploy.md: compose file path, schema path, env vars from Main.scala, that the process does not apply DDL, that Docker must be started by the operator, listen port, no auth, loopback. ";
user_prompt += "Say the timer scrape is not started. Say /uni is not served. Do not tell the reader to resume any workflow. ";
user_prompt += "Outline lead:\n" + outline_text;
let user_docs = agent(user_prompt, #{
    label: "write:users",
    capability_mode: "all",
    output_schema: note_schema,
});

let dev_prompt = rules;
dev_prompt += "Write " + root + "/docs/developers/architecture.md, " + root + "/docs/developers/build.md, and " + root + "/docs/developers/decisions/0001-github-pages.md. ";
dev_prompt += "architecture.md: firmware, CAD, platform/api, platform/web, dash, dashUni, dashGlyphora. Link the existing platform/docs/design/openapi.yaml as the API contract. Do not paste the spec. ";
dev_prompt += "State which Uni controls run on POST :scrape and which types are on disk but not mounted. Read PlatformServer and ScrapeService before you write that paragraph. ";
dev_prompt += "build.md: one command per module, serial, ./mill -j 1 from platform/. CAD commands from cad/README.md, one at a time. Firmware pio commands from firmware/README.md. ";
dev_prompt += "ADR 0001: static HTML in docs/ uploaded by GitHub Actions. No Jekyll and no docs framework, because the deploy contract is the docs directory itself and the visual design is custom. Status Accepted. Date 2026-12-04. ";
dev_prompt += "Outline lead:\n" + outline_text;
let dev_docs = agent(dev_prompt, #{
    label: "write:developers",
    capability_mode: "all",
    output_schema: note_schema,
});

let readme_prompt = rules;
readme_prompt += "Update " + root + "/README.md so a newcomer can see the whole repo. Keep the hardware paragraph and the true firmware and CAD status. ";
readme_prompt += "Add rows for platform/, docs/, and the microsite pages. Link docs/use.html, docs/deploy.html, docs/develop.html, and docs/device.html. ";
readme_prompt += "Add a short pointer at the end of firmware/README.md and cad/README.md to the root README and to docs/develop.html. Do not rewrite those READMEs. ";
readme_prompt += "Do not claim Pages is already live. Say the workflow file publishes docs/ after it is on the default branch and Pages is set to GitHub Actions. ";
let readmes = agent(readme_prompt, #{
    label: "write:readmes",
    capability_mode: "all",
    output_schema: note_schema,
});

let site_prompt = rules;
site_prompt += "Build the microsite in " + root + "/docs as static files: index.html, use.html, deploy.html, develop.html, device.html, assets/site.css, .nojekyll. ";
site_prompt += "Read /home/worxbend/.agents/skills/frontend-design/SKILL.md and the accessibility section of frontend-ui-engineering before writing CSS. ";
site_prompt += "Subject: a small square printed puck that listens to room sensors. Hero is the real preview image in docs/assets/renders/, with alt text that says it is a CAD preview and the case is not printed. ";
site_prompt += "Copy platform/web/fonts Atkinson Hyperlegible woff2 files and OFL.txt into docs/assets/fonts/ and use that face. Do not load a remote font. ";
site_prompt += "Reject the generic looks: cream and terracotta, acid green on black, identical rounded cards, purple gradients, all-caps eyebrows, middle-dot meta lines. ";
site_prompt += "One CSS file. Shared header with links to the five pages. Skip link. Visible focus. Contrast at least 4.5:1. Reduced motion. Readable at 320px and at 1100px. No JavaScript. ";
site_prompt += "Page copy matches the markdown you can read under docs/users and docs/developers. If a markdown file is missing, write the HTML from the source files, not from guesswork. ";
site_prompt += "device.html shows the copied renders and the nominal size only if cad/README.md or parameters.py states it. ";
site_prompt += "Render note:\n" + render_text;
let site = agent(site_prompt, #{
    label: "write:site",
    capability_mode: "all",
    output_schema: note_schema,
});

let action_prompt = rules;
action_prompt += "Add " + root + "/.github/workflows/pages.yml. ";
action_prompt += "Trigger on push to the default branch when docs/** or the workflow file changes, plus workflow_dispatch. Do not use pull_request_target. ";
action_prompt += "permissions contents read at workflow level. The deploy job adds pages write and id-token write. ";
action_prompt += "concurrency group pages, cancel-in-progress false. timeout-minutes on the job. ubuntu-latest. ";
action_prompt += "Upload the docs directory with the official upload-pages-artifact and deploy-pages actions. No npm build. ";
action_prompt += "Pin checkout, configure-pages, upload-pages-artifact, and deploy-pages to full commit SHAs. Look up each SHA with gh api for the current release tag, and put the tag in a comment. Do not pin a tag ref. ";
action_prompt += "Read /home/worxbend/.agents/skills/github-actions-advanced/SKILL.md first. No expression from an event payload inside run:. ";
action_prompt += "If actionlint is on PATH, run it on this file and fix what it reports. ";
let actions = agent(action_prompt, #{
    label: "write:actions",
    capability_mode: "all",
    output_schema: note_schema,
});

let write_bits = [user_docs, dev_docs, readmes, site, actions];
let write_names = ["users", "developers", "readmes", "site", "actions"];
let wi = 0;
for w in write_bits {
    let line = write_names[wi] + ": failed";
    if w != () && w.success && w.output.summary != () {
        line = write_names[wi] + ": " + as_text(w.output.summary);
    }
    log(line);
    wi += 1;
}

phase("Critique");
let critique_jobs = [];
critique_jobs.push(#{
    prompt: rules + "Adversarial fact check of the new docs and HTML under " + root + "/docs and " + root + "/README.md. Open PlatformServer, Main.scala, cad/README.md, and firmware/README.md. findings lists false or unverifiable claims only. Each evidence quote is a path and the line that disproves the claim. Empty findings is allowed only after you have read both the doc and the source. Max 12.",
    label: "critique:facts",
    capability_mode: "read-only",
    output_schema: finding_schema,
});
critique_jobs.push(#{
    prompt: rules + "Review " + root + "/docs/index.html and assets/site.css against frontend-design. findings lists concrete defects: missing alt text, remote font, unreadable contrast, no skip link, generic card grid, a page that claims a photo of a printed case, or a broken relative image path. evidence is the file and the line. Empty only after reading the HTML and CSS. Max 12.",
    label: "critique:design",
    capability_mode: "read-only",
    output_schema: finding_schema,
});
critique_jobs.push(#{
    prompt: rules + "Review " + root + "/.github/workflows/pages.yml. findings lists missing permissions, a tag pin instead of a SHA, a deploy on pull_request_target, an artifact path other than docs, or a trigger that ignores docs/**. evidence is the line. If the file is missing, one finding says so. Max 12.",
    label: "critique:actions",
    capability_mode: "read-only",
    output_schema: finding_schema,
});
let critiques = parallel(critique_jobs);

let findings = [];
for c in critiques {
    if c != () && c.success && c.output.findings != () {
        for f in c.output.findings {
            findings.push(f);
        }
    }
}
log(findings.len().to_string() + " critique findings");

phase("Repair");
if findings.len() > 0 {
    let repair_prompt = rules;
    repair_prompt += "Fix only these confirmed findings. Do not restyle unrelated files. Do not edit firmware, cad, or platform sources. ";
    repair_prompt += "Re-read each cited file before editing. ";
    repair_prompt += json_encode(findings);
    let repair = agent(repair_prompt, #{
        label: "repair",
        capability_mode: "all",
        output_schema: note_schema,
    });
    if repair != () && repair.success && repair.output.summary != () {
        log(as_text(repair.output.summary));
    } else {
        log("repair failed");
    }
} else {
    log("no findings to repair");
}

phase("Confirm");
let confirm_jobs = [];
confirm_jobs.push(#{
    prompt: rules + "Re-read the docs and README after repair. findings lists any claim that is still false against Main.scala, PlatformServer, cad/README.md, or firmware/README.md. Empty if the pages match those sources. Max 8.",
    label: "confirm:facts",
    capability_mode: "read-only",
    output_schema: finding_schema,
});
confirm_jobs.push(#{
    prompt: rules + "Confirm the Pages workflow and the render files. findings lists a missing docs/index.html, a missing docs/.nojekyll, a missing preview png under docs/assets/renders/, or a pages.yml problem that is still present. Empty if those files exist and the workflow uploads docs. Max 8.",
    label: "confirm:files",
    capability_mode: "read-only",
    output_schema: finding_schema,
});
let confirms = parallel(confirm_jobs);

let left = [];
for c in confirms {
    if c != () && c.success && c.output.findings != () {
        for f in c.output.findings {
            left.push(f);
        }
    }
}
log(left.len().to_string() + " findings remain");

complete(#{
    root: root,
    critique: findings.len(),
    remaining: left.len(),
    remaining_findings: left,
    renders: render_text,
});
