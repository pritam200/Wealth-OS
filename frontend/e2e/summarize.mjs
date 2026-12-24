// Merges .ui-audit/<phase>/results/*.json into a table. Usage: node e2e/summarize.mjs <phase>
import fs from 'node:fs';
import path from 'node:path';
const phase = process.argv[2] ?? 'after';
const dir = path.resolve('.ui-audit', phase, 'results');
const rows = fs.readdirSync(dir).filter(f => f.endsWith('.json')).map(f => JSON.parse(fs.readFileSync(path.join(dir, f), 'utf8')));
const bad = rows.filter(r => r.pageScrollOverflowPx > 0 || r.overflowing.length || r.consoleErrors.length || r.failedRequests.length);
console.log(`${rows.length} cases, ${bad.length} with findings`);
for (const r of bad.sort((a, b) => a.route.localeCompare(b.route))) {
  console.log(`- ${r.route} @ ${r.viewport}: overflow=${r.pageScrollOverflowPx}px`, r.overflowing.slice(0, 3).join(' | '), r.consoleErrors.slice(0, 1).map(e => e.replace(/\s+/g, ' ').slice(0, 140)).join(' | '), r.failedRequests.slice(0, 2).join(' | '));
}
const unm = new Set(rows.flatMap(r => r.unmocked));
console.log('Unmocked endpoints:', [...unm].join(', '));
