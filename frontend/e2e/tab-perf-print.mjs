import fs from 'node:fs';
const phase = process.argv[2] ?? 'after';
for (const f of fs.readdirSync(`.ui-audit/tab-perf/${phase}`).filter(f => f.startsWith('timing-'))) {
  const d = JSON.parse(fs.readFileSync(`.ui-audit/tab-perf/${phase}/${f}`, 'utf8'));
  const { rows, ...rest } = d;
  console.log(JSON.stringify(rest));
  console.log(rows.map(r => `${r.tab}${r.kind[0]}:${r.indicatorMs === null ? '-' : Math.round(r.indicatorMs)}/${r.paintMs}/${r.settledMs}/${r.gets}`).join('  '));
}
