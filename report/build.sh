#!/usr/bin/env bash
# Builds report/build/report.pdf from REPORT.md, so the Markdown stays the one source of the text.
#   report/build.sh          build the PDF
# report.tex holds the layout (A4, 11 pt, cover page, "X / Y" page numbers); this script turns the body of
# REPORT.md, from "1. Design" to the end of the Discussion, into build/body.tex. The template's instruction
# lines are left out; diagrams are included from their paths in REPORT.md.
# Needs pandoc 3 and XeLaTeX.
set -euo pipefail
cd -- "$(dirname -- "$0")"
mkdir -p build

python3 - ../REPORT.md build/body.md <<'PY'
import re, sys
text = open(sys.argv[1], encoding="utf-8").read()
body = text[text.index("## 1. Design"):text.index("**END OF REPORT**")]
# Start the Prototype part on a new page so its page limit can be checked; the Discussion follows it directly.
body = re.sub(r"(?m)^((?:## 2\.) .*)$", lambda m: "```{=latex}\n\\clearpage\n```\n\n" + m.group(1), body)
body = re.sub(r"(?m)^_\(.*?\)_\\?\s*$\n?", "", body)          # template instruction lines
body = re.sub(r"(?m)^\.\.\.\s*$\n?", "", body)
body = re.sub(r"(?m)^\[XML file\]\([^)]*\)\s*$\n?", "", body)  # draw.io source links: useful on GitHub, not in the PDF                 # template placeholders
body = re.sub(r"(?m)^(#{2,3}) \d+(\.\d+)*\. ", r"\1 ", body)   # LaTeX numbers the sections itself
body = re.sub(r"(?m)^---\s*$", "", body)                       # horizontal rules between parts
open(sys.argv[2], "w", encoding="utf-8").write(body)
PY

pandoc build/body.md -f markdown-implicit_figures -t latex --shift-heading-level-by=-1 --no-highlight -o build/body.tex

# every table gets a full grid: a line between columns and after every row
python3 - build/body.tex <<'PY'
import sys
path = sys.argv[1]
out, spec, inside, body = [], False, False, False
for line in open(path, encoding="utf-8").read().split("\n"):
    if line.startswith("\\begin{longtable}[]{@{}"):
        inside, spec, body = True, True, False
        out.append(line.replace("{@{}", "{|", 1))
    elif spec:  # one column per line; the last ends the spec
        line = line.replace("(\\linewidth - ", "(\\linewidth - 2\\tabcolsep - 3pt - ")  # room for the outer padding and the lines
        out.append(line[:-4] + "|}" if line.endswith("@{}}") else line + "|")
        spec = not line.endswith("@{}}")
    elif inside and line.startswith(("\\toprule", "\\midrule")):
        out.append("\\hline")
    elif inside and line.startswith("\\bottomrule"):
        pass  # the last row already ends with a line
    elif inside and line.startswith("\\endlastfoot"):
        body = True
        out.append(line)
    elif inside and line.startswith("\\end{longtable}"):
        inside = body = False
        out.append(line)
    elif body and line.rstrip().endswith("\\\\"):
        out += [line, "\\hline"]
    else:
        out.append(line)
text = "\n".join(out)
# Keep each protocol message together instead of splitting it across pages.
import re
text = re.sub(r"\\begin\{verbatim\}.*?\\end\{verbatim\}",
              lambda match: "\\begin{minipage}{\\linewidth}\n" + match.group(0) + "\n\\end{minipage}\\par\\medskip",
              text, flags=re.S)
# a code-style path may break after a slash, instead of running out of its cell
import re
text = re.sub(r"\\texttt\{([^{}]*)\}", lambda m: "\\texttt{" + m.group(1).replace("/", "/\\allowbreak{}") + "}", text)
open(path, "w", encoding="utf-8").write(text)
PY
for _ in 1 2; do # twice, so that "X / Y" knows Y
    xelatex -interaction=nonstopmode -halt-on-error -output-directory=build report.tex >build/xelatex.log 2>&1 ||
        { tail -30 build/xelatex.log; exit 1; }
done
echo "report/build/report.pdf: $(pdfinfo build/report.pdf | awk '/^Pages/{print $2}') pages"
