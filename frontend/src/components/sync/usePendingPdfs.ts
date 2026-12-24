import { useCallback, useEffect, useState } from 'react';
import { gmailApi } from '../../api/gmail';
import type { PendingPdf } from '../../api/gmail';

/**
 * Statement PDFs that need a password, loaded once and shared by the tab badge and its panel.
 * `items` are the user's own (and not-yet-attributed) statements — the only ones the badge counts.
 * `family` are family members' statements found in the inbox: listed apart, never unlocked or imported.
 */
export function usePendingPdfs() {
  const [items, setItems] = useState<PendingPdf[]>([]);
  const [family, setFamily] = useState<PendingPdf[]>([]);
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);

  const reload = useCallback(() => {
    setFailed(false);
    const own = gmailApi.getPendingPdfs()
      .then(({ data }) => setItems(data.filter((p) => p.status !== 'FAMILY_HELD' && p.holderRole !== 'FAMILY')))
      .catch(() => setFailed(true));
    // Optional: an older server has no family list, which only means nothing is shown there.
    const fam = (gmailApi.getFamilyPdfs?.() ?? Promise.resolve({ data: [] as PendingPdf[] }))
      .then(({ data }) => setFamily(Array.isArray(data) ? data : []))
      .catch(() => setFamily([]));
    return Promise.all([own, fam]).then(() => undefined).finally(() => setLoading(false));
  }, []);

  useEffect(() => { void reload(); }, [reload]);

  return { items, family, loading, failed, reload };
}

export type PendingPdfsController = ReturnType<typeof usePendingPdfs>;
