export interface AiProvenanceData {
  dataTimestamp?: string | null;
  methodology?: string | null;
  dataSources?: string[] | null;
  confidence?: string | null;
  limitations?: string[] | null;
}

/** Server times without a zone are IST; a time with its own zone is converted to IST. */
function formatIst(value: string): string {
  const hasZone = /(Z|[+-]\d{2}:?\d{2})$/.test(value);
  const d = new Date(hasZone ? value : `${value}+05:30`);
  if (Number.isNaN(d.getTime())) return value;
  return `${d.toLocaleString('en-IN', {
    timeZone: 'Asia/Kolkata', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', hour12: true,
  })} IST`;
}

const CONFIDENCE_TONE: Record<string, string> = {
  HIGH: 'text-bull border-bull/30 bg-bull/5',
  MEDIUM: 'text-amber-300 border-amber-300/30 bg-amber-300/5',
  LOW: 'text-bear border-bear/30 bg-bear/5',
};

/** Where an AI answer's figures came from, how sure it is, and what it could not cover. */
export function AiProvenance({ data, maxLimitations }: { data: AiProvenanceData; maxLimitations?: number }) {
  const limitations = data.limitations ?? [];
  const shown = maxLimitations ? limitations.slice(0, maxLimitations) : limitations;
  const hasSources = (data.dataSources?.length ?? 0) > 0;
  if (!data.confidence && !data.dataTimestamp && !data.methodology && !hasSources && limitations.length === 0) return null;

  const tone = data.confidence ? CONFIDENCE_TONE[data.confidence.toUpperCase()] ?? CONFIDENCE_TONE.MEDIUM : '';
  return (
    <div className="mt-2 pt-2 border-t border-surface-border/50 text-2xs text-gray-500 space-y-0.5">
      {data.confidence && (
        <div>
          <span className={`inline-block px-1.5 py-0.5 rounded border font-semibold ${tone}`}>
            Confidence: {data.confidence.toLowerCase()}
          </span>
        </div>
      )}
      {data.methodology && <div>Method: {data.methodology}</div>}
      {hasSources && <div>Sources: {data.dataSources!.join('; ')}</div>}
      {data.dataTimestamp && <div>Data as of: {formatIst(data.dataTimestamp)}</div>}
      {shown.map((lim, idx) => (
        <div key={idx} className="text-amber-300/80">Limitation: {lim}</div>
      ))}
    </div>
  );
}
