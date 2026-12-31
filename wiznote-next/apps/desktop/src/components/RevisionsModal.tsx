import type { RevisionMeta } from "../services/coreBridge";

interface RevisionsModalProps {
  noteTitle: string;
  revisions: RevisionMeta[];
  loading: boolean;
  selectedRevId: string | null;
  previewBody: string;
  canRestore: boolean;
  onSelectRevision: (revId: string) => void;
  onRestoreRevision: () => void;
  onClose: () => void;
}

function formatRevTime(ms: number): string {
  if (!ms || ms <= 0) return "未知时间";
  const d = new Date(ms);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

export function RevisionsModal({
  noteTitle,
  revisions,
  loading,
  selectedRevId,
  previewBody,
  canRestore,
  onSelectRevision,
  onRestoreRevision,
  onClose,
}: RevisionsModalProps) {
  return (
    <div className="modal-backdrop" onClick={onClose}>
      <div className="modal-card" style={{ maxWidth: 820, width: "90vw" }} onClick={(e) => e.stopPropagation()}>
        <div className="modal-header">
          <h3>历史版本 · {noteTitle}</h3>
          <button type="button" className="btn-account" onClick={onClose}>
            关闭
          </button>
        </div>
        {loading ? (
          <div className="empty-state" style={{ padding: "24px 0" }}>
            正在加载历史版本…
          </div>
        ) : revisions.length === 0 ? (
          <div className="empty-state" style={{ padding: "24px 0" }}>
            暂无历史版本记录
          </div>
        ) : (
          <div style={{ display: "grid", gridTemplateColumns: "220px 1fr", gap: 12, minHeight: 320, maxHeight: 440 }}>
            <div style={{ overflowY: "auto", borderRight: "1px solid #e5e7eb", paddingRight: 8, display: "flex", flexDirection: "column", gap: 6 }}>
              {revisions.map((rev) => (
                <button
                  key={rev.rev_id}
                  type="button"
                  className={`note-card ${selectedRevId === rev.rev_id ? "active" : ""}`}
                  style={{ textAlign: "left" }}
                  onClick={() => onSelectRevision(rev.rev_id)}
                >
                  <div className="note-title">v{rev.version || rev.rev_id}</div>
                  <div className="note-meta">
                    <span>{formatRevTime(rev.created_at)}</span>
                    {rev.author && <span>{rev.author}</span>}
                  </div>
                </button>
              ))}
            </div>
            <div style={{ overflowY: "auto", display: "flex", flexDirection: "column" }}>
              <pre
                style={{
                  flex: 1,
                  margin: 0,
                  padding: 12,
                  background: "#f9fafb",
                  border: "1px solid #e5e7eb",
                  borderRadius: 6,
                  whiteSpace: "pre-wrap",
                  wordBreak: "break-word",
                  fontSize: 13,
                  lineHeight: 1.6,
                }}
              >
                {previewBody || "点击左侧版本查看快照内容"}
              </pre>
            </div>
          </div>
        )}
        <div className="modal-actions" style={{ marginTop: 12, display: "flex", justifyContent: "flex-end", gap: 8 }}>
          {canRestore && selectedRevId && previewBody && (
            <button type="button" className="btn-primary" onClick={onRestoreRevision}>
              恢复此版本
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
