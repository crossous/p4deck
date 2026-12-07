// A stand-in for the p4 CLI with invented data, used by the tests.
//   change 1001: submitted by bob (edit, add, delete)
//   change 1002: pending in alice's workspace (edit, add)
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const WS = join(here, "ws");
let args = process.argv.slice(2);
let tagged = false;
let stdinArgs = false;
while (args.length && args[0].startsWith("-")) {
  const a = args.shift();
  if (a === "-ztag" || a === "-Mj") tagged = true;
  else if (a === "-x") { args.shift(); stdinArgs = true; }
}
const cmd = args.shift();
if (stdinArgs) args = args.concat(readFileSync(0, "utf8").split(/\r?\n/).filter(Boolean));
const out = (o) => process.stdout.write(JSON.stringify(o) + "\n");
const text = (s) => process.stdout.write(s);
const flags = new Set(args.filter((a) => a.startsWith("-")));
const operands = args.filter((a) => !a.startsWith("-"));

const D = "//depot/main/Source/Game/";
const change1001 = {
  change: "1001", user: "bob", client: "bob-main", status: "submitted", desc: "Ship: clamp speed and add a trail\n",
  depotFile0: D + "Ship.cpp", action0: "edit", rev0: "4", type0: "text",
  depotFile1: D + "Trail.cpp", action1: "add", rev1: "1", type1: "text",
  depotFile2: D + "OldTrail.cpp", action2: "delete", rev2: "3", type2: "text",
  depotFile3: D + "ship_icon.png", action3: "edit", rev3: "2", type3: "binary+F",
};
const change1002 = { change: "1002", user: "alice", client: "alice-main", status: "pending", desc: "Score: count combo hits\n" };

switch (cmd) {
  case "info":
    out({ userName: "alice", clientName: "alice-main", clientRoot: WS });
    break;
  case "describe": {
    const n = operands[0];
    if (tagged) {
      if (n === "1001") out(change1001);
      else if (n === "1002") out(change1002);
      else out({ generic: 17, severity: 3, data: `Change ${n} unknown.` });
    } else if (n === "1001") {
      text(`Change 1001 by bob@bob-main on 2026/11/30 10:00:00

\tShip: clamp speed and add a trail

Affected files ...

... ${D}Ship.cpp#4 edit
... ${D}Trail.cpp#1 add
... ${D}OldTrail.cpp#3 delete
... ${D}ship_icon.png#2 edit

Differences ...

==== ${D}Ship.cpp#4 (text) ====

@@ -10,6 +10,7 @@
 void Ship::Tick(float Dt)
 {
     Velocity += Thrust * Dt;
+    Velocity = ClampLength(Velocity, MaxSpeed);
     Position += Velocity * Dt;
 }

@@ -40,4 +41,4 @@
 float Ship::GetSpeed() const
 {
-    return Velocity.Length();
+    return Velocity.Size();
 }

==== ${D}ship_icon.png#2 (binary+F) ====

`);
    }
    break;
  }
  case "print": {
    const spec = operands[0];
    if (spec.startsWith(D + "Trail.cpp")) text('#include "Trail.h"\n\nvoid Trail::Add(Vector2 P)\n{\n    Points.Push(P);\n}\n');
    else if (spec.startsWith(D + "OldTrail.cpp")) text("// old trail\nvoid OldTrail() {}\n");
    else if (spec.startsWith(D + "Score.cpp")) text("int Score::Add(int Points)\n{\n    Total += Points;\n    return Total;\n}\n");
    else { process.stderr.write(`${spec} - no such file(s).\n`); process.exitCode = 1; }
    break;
  }
  case "opened":
    out({ depotFile: D + "Score.cpp", action: "edit", haveRev: "2", rev: "2", type: "text", change: "1002" });
    out({ depotFile: D + "Combo.cpp", action: "add", haveRev: "", rev: "1", type: "text", change: "1002" });
    break;
  case "where":
    for (const p of operands) out({ depotFile: p, clientFile: p.replace("//depot/main/", "//alice-main/"), path: join(WS, p.slice(D.length)) });
    break;
  case "diff":
    text(`--- ${D}Score.cpp\t2026/11/30 09:00:00
+++ ${join(WS, "Score.cpp")}\t2026/12/01 09:00:00
@@ -1,5 +1,6 @@
 int Score::Add(int Points)
 {
-    Total += Points;
+    Combo = Points > 0 ? Combo + 1 : 0;
+    Total += Points * (1 + Combo / 10);
     return Total;
 }
`);
    break;
  default:
    process.stderr.write(`mock p4: ${cmd} not supported\n`);
    process.exitCode = 1;
}
