import type { PendingOpRecord } from "../services/coreBridge";

interface PendingOpsModalProps {
  ops: PendingOpRecord[];
  onRetry: (opId: string) => void;
  onDiscard: (opId: string) => void;
  onFlushAll: () => void;
  onClose: () => void;
}

const OP_LABELS: Record<string, string> = {
  create: "新建",
  update: "更新",
  delete: "删除",
  restore: "恢复",
  move: "移动/重命名",
};

export function PendingOpsModal({
  ops,
  onRetry,
  onDiscard,
  onFlushAll,
  onClose,
}: PendingOpsModalProps) {
  return (
    <div className="modal-backdrop" onClick={onClose}>
      <div className="modal-card" style={{ maxWidth: 640 }} onClick={(e) => e.stopPropagation()}>
        <div className="modal-header">
          <h3>离线待同步队列（{ops.length}）</h3>
          <button type="button" className="btn-account" onClick={onClose}>
            关闭
          </button>
        </div>
        {ops.length === 0 ? (
          <div className="empty-state" style={{ padding: "24px 0" }}>
            当前没有待同步任务
          </div>
        ) : (
          <div style={{ maxHeight: 360, overflowY: "auto", display: "flex", flexDirection: "column", gap: 8 }}>
            {ops.map((op) => (
              <div
                key={op.op_id}
                style={{
                  border: "1px solid #e5e7eb",
                  borderRadius: 6,
                  padding: "10px 12px",
                  display: "flex",
                  justifyContent: "space-between",
                  alignItems: "center",
                  gap: 12,
                }}
              >
                <div style={{ minWidth: 0, flex: 1 }}>
                  <div style={{ fontSize: 13, fontWeight: 600 }}>
                    {op.entity_type} · {OP_LABELS[op.op_type] ?? op.op_type}
                    {op.retry_count >= 8 && (
                      <span className="badge-ro" style={{ marginLeft: 6 }}>
                        已暂停重试
                      </span>
                    )}
                  </div>
                  <div style={{ fontSize: 12, color: "#6b7280", wordBreak: "break-all" }}>
                    ID: {op.entity_id} · 重试 {op.retry_count} 次
                  </div>
                  {op.last_error && (
                    <div style={{ fontSize: 12, color: "#b91c1c", marginTop: 4, wordBreak: "break-word" }}>
                      {op.last_error}
                    </div>
                  )}
                </div>
                <div style={{ display: "flex", gap: 6, flexShrink: 0 }}>
                  <button type="button" className="btn-account" onClick={() => onRetry(op.op_id)}>
                    重试
                  </button>
                  <button
                    type="button"
                    className="btn-toolbar-danger"
                    onClick={() => onDiscard(op.op_id)}
                  >
                    丢弃
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}
        <div className="modal-actions" style={{ marginTop: 12, display: "flex", justifyContent: "flex-end", gap: 8 }}>
          {ops.length > 0 && (
            <button type="button" className="btn-primary" onClick={onFlushAll}>
              立即同步队列
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
