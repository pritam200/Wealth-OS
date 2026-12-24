import { useEffect, useState } from 'react';
import { Download } from 'lucide-react';
import { statementsApi } from '../../api/statements';
import type { StatementSummary, TablePreview } from '../../api/statements';
import { errorText } from '../../utils/dates';
import { Button, EmptyState, LoadFailure, Skeleton, TableScroll } from '../shared';

/**
 * Inline view of the stored original. A PDF is fetched through the authenticated client (a plain
 * <iframe src> cannot send the bearer token) and shown from a blob URL; CSV / Excel get a parsed table
 * of the first rows. The URL is revoked when the view goes away so the bytes don't linger in memory.
 */
export function StatementPreview({ statement, onDownload }: { statement: StatementSummary; onDownload: () => void }) {
  return statement.format === 'PDF'
    ? <PdfView id={statement.id} onDownload={onDownload} />
    : <TableView id={statement.id} onDownload={onDownload} />;
}

function PdfView({ id, onDownload }: { id: number; onDownload: () => void }) {
  const [url, setUrl] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    let created: string | null = null;
    setUrl(null);
    setError(null);
    statementsApi.file(id)
      .then(res => {
        if (!alive) return;
        created = URL.createObjectURL(new Blob([res.data], { type: 'application/pdf' }));
        setUrl(created);
      })
      .catch(e => alive && setError(errorText(e, 'The original could not be loaded.')));
    return () => {
      alive = false;
      if (created) URL.revokeObjectURL(created);
    };
  }, [id]);

  if (error) return <LoadFailure what={`the original (${error})`} />;
  if (!url) return <Skeleton className="h-[60vh] w-full" />;
  return (
    <div className="space-y-2">
      <object data={url} type="application/pdf" aria-label="Statement PDF" className="w-full h-[65vh] rounded-card border border-surface-border">
        <EmptyState
          title="This browser can't show PDFs inline"
          description="Download the original to open it in a PDF reader."
          action={<Button Icon={Download} size="sm" onClick={onDownload}>Download</Button>}
        />
      </object>
      <p className="text-2xs text-gray-600">
        This is the file exactly as it was received. A password-protected PDF stays locked here — your PDF reader will ask for the password.
      </p>
    </div>
  );
}

function TableView({ id, onDownload }: { id: number; onDownload: () => void }) {
  const [data, setData] = useState<TablePreview | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    setData(null);
    setError(null);
    statementsApi.preview(id)
      .then(res => alive && setData(res.data))
      .catch(e => alive && setError(errorText(e, 'The preview could not be loaded.')));
    return () => { alive = false; };
  }, [id]);

  if (error) return <LoadFailure what={`the preview (${error})`} />;
  if (!data) return <Skeleton className="h-48 w-full" />;
  if (data.kind !== 'TABLE' || data.rows.length === 0) {
    return (
      <EmptyState
        title="No table preview available"
        description="The file could not be read as a table. The original is stored — download it to open it in a spreadsheet."
        action={<Button Icon={Download} size="sm" onClick={onDownload}>Download</Button>}
      />
    );
  }
  const [head, ...body] = data.rows;
  return (
    <div className="space-y-2">
      <TableScroll className="max-h-[60vh]">
        <table className="data-table" aria-label="File preview">
          <thead><tr>{head.map((c, i) => <th key={i}>{c}</th>)}</tr></thead>
          <tbody>
            {body.map((r, ri) => (
              <tr key={ri}>{head.map((_, ci) => <td key={ci}>{r[ci] ?? ''}</td>)}</tr>
            ))}
          </tbody>
        </table>
      </TableScroll>
      {data.truncated && <p className="text-2xs text-gray-600">Showing the first {data.rows.length} rows. Download the original for the rest.</p>}
    </div>
  );
}
