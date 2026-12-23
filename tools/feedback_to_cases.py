#!/usr/bin/env python3
"""Turns "wrong answer" reports exported from a pilot into draft benchmark cases, with made-up names.

Usage:
    python3 tools/feedback_to_cases.py [--names names.txt] majordome-feedback-*.json > draft-cases.json

The reports stay on the machine where they were downloaded: never commit them. This script replaces, the same
way in every report, what it can recognise (URLs, host names, e-mail addresses, IP addresses, home and workspace
paths, the reporting user) and every name listed in names.txt (one per line, e.g. the jobs, repositories and people
of the pilot; "real = fake" to choose the made-up name). Read every draft before it goes into cases.json: what the
script does not know, it does not replace. It prints to stderr the words it left that look like names, to check.
"""
import argparse
import json
import re
import sys

URL = re.compile(r"\b(?:https?|ssh|git)://[^\s'\"<>)\]]+")
SCP_GIT = re.compile(r"\b[\w.-]+@[\w.-]+:[\w./-]+?\.git\b")
EMAIL = re.compile(r"\b[\w.+-]+@[\w-]+(?:\.[\w-]+)+\b")
IP = re.compile(r"\b(?:\d{1,3}\.){3}\d{1,3}\b")
HOST = re.compile(r"\b(?:[a-z0-9-]+\.)+(?:com|net|org|io|it|eu|de|fr|local|lan|corp|internal|intra)\b", re.I)
HOME = re.compile(r"(/home/|/Users/|C:\\Users\\)([\w.-]+)")
WORKSPACE = re.compile(r"(workspace[/\\])([\w.%@-]+)")
# Kept as they are: they are Jenkins', not the pilot's.
KEEP = {"jenkins.io", "plugins.jenkins.io", "github.com", "gitlab.com", "bitbucket.org", "docker.io",
        "index.docker.io", "repo.maven.apache.org", "registry.npmjs.org", "pypi.org", "proxy.golang.org",
        "example.com"}
NAME_LIKE = re.compile(r"\b[a-z][a-z0-9]*(?:[-_][a-z0-9]+)+\b")


class Anonymizer:
    def __init__(self, names):
        self.map = {}
        self.counters = {}
        for real, fake in names:
            self.map[real] = fake or self._fake("name")

    def _fake(self, kind):
        n = self.counters.get(kind, 0)
        self.counters[kind] = n + 1
        letter = "abcdefghijklmnopqrstuvwxyz"[n % 26] + (str(n // 26) if n >= 26 else "")
        return {"url": f"https://site-{letter}.example.com/path", "email": f"person-{letter}@example.com",
                "ip": f"10.0.0.{n + 10}", "host": f"host-{letter}.example.com", "user": f"user-{letter}",
                "workspace": f"job-{letter}", "name": f"name-{letter}"}[kind]

    def _sub(self, kind, value):
        if value not in self.map:
            self.map[value] = self._fake(kind)
        return self.map[value]

    def text(self, s):
        if not s:
            return s
        for real in sorted((k for k in self.map if k), key=len, reverse=True):
            # Whole words only: a user "ana" must not change "banana".
            s = re.sub(r"(?<![\w-])" + re.escape(real) + r"(?![\w-])", lambda _m, f=self.map[real]: f, s)
        s = URL.sub(lambda m: m.group(0) if any(k in m.group(0) for k in KEEP) else self._sub("url", m.group(0)), s)
        s = SCP_GIT.sub(lambda m: self._sub("url", m.group(0)), s)
        s = EMAIL.sub(lambda m: self._sub("email", m.group(0)), s)
        s = IP.sub(lambda m: m.group(0) if m.group(0).startswith(("127.", "0.")) else self._sub("ip", m.group(0)), s)
        s = HOST.sub(lambda m: m.group(0) if m.group(0).lower() in KEEP or m.group(0).endswith("example.com")
                     else self._sub("host", m.group(0)), s)
        s = HOME.sub(lambda m: m.group(1) + ("jenkins" if m.group(2) == "jenkins" else self._sub("user", m.group(2))), s)
        s = WORKSPACE.sub(lambda m: m.group(1) + self._sub("workspace", m.group(2)), s)
        return s


def draft(report, anon, number):
    turns = report.get("conversation", [])
    users = [t["text"] for t in turns if t.get("kind") == "USER"]
    replies = [t["text"] for t in turns if t.get("kind") == "ASSISTANT"]
    tools = [t["tool"] for t in turns if t.get("tool")]
    if report.get("user") and report["user"] not in anon.map:
        anon.map[report["user"]] = anon._fake("user")  # before the texts, which may name them
    return {
        "id": f"pilot-{number:03d}",
        "_comment": anon.text("From the pilot. What went wrong: " + (report.get("note") or "(no note)")
                              + " | The reply that was reported: " + (replies[-1] if replies else "")[:600]),
        "user": "dev",
        "prompt": anon.text(users[-1] if users else ""),
        "history": [anon.text(u) for u in users[:-1]],
        "_toolsCalledThen": tools,
        "anyOfTools": [],
        "mustMention": [],
    }


def main(argv):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--names", help="file with one name per line to replace ('real = fake' to choose the fake one)")
    p.add_argument("reports", nargs="+")
    a = p.parse_args(argv)
    names = []
    if a.names:
        for line in open(a.names, encoding="utf-8"):
            line = line.strip()
            if line and not line.startswith("#"):
                real, _, fake = line.partition("=")
                names.append((real.strip(), fake.strip()))
    anon = Anonymizer(names)
    cases = []
    for i, path in enumerate(a.reports, 1):
        with open(path, encoding="utf-8") as f:
            cases.append(draft(json.load(f), anon, i))
    out = json.dumps({"cases": cases}, ensure_ascii=False, indent=2)
    fakes = " ".join(anon.map.values())
    tools = {t for c in cases for t in c["_toolsCalledThen"]}
    left = sorted({w for w in NAME_LIKE.findall(out)
                   if w not in fakes and w not in tools and not w.startswith("pilot-")})
    print(out)
    if left:
        print("Words that look like names and were left as they are (add the pilot's to --names):\n  "
              + ", ".join(left), file=sys.stderr)


if __name__ == "__main__":
    main(sys.argv[1:])
