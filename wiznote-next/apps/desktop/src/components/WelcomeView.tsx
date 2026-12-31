import { useMemo } from "react";
import type { KnowledgeBase, NoteItem } from "../services/coreBridge";

interface WelcomeViewProps {
  kbs: KnowledgeBase[];
  notes: NoteItem[];
  onOpenNote: (kbId: string, noteId: string) => void;
  onCreatePersonalNote: () => void;
}

export function WelcomeView({
  kbs,
  notes,
  onOpenNote,
  onCreatePersonalNote,
}: WelcomeViewProps) {
  const kbMap = useMemo(() => new Map(kbs.map((k) => [k.kb_id, k])), [kbs]);
  const activeNotes = useMemo(() => notes.filter((n) => !n.is_deleted), [notes]);

  const recentEdited = useMemo(
    () =>
      [...activeNotes]
        .sort((a, b) => b.updated_at.localeCompare(a.updated_at))
        .slice(0, 8),
    [activeNotes]
  );

  const recentRead = useMemo(
    () =>
      activeNotes
        .filter((n) => Boolean(n.last_opened_at))
        .sort((a, b) =>
          (b.last_opened_at ?? "").localeCompare(a.last_opened_at ?? "")
        )
        .slice(0, 8),
    [activeNotes]
  );

  const unreadNotes = useMemo(
    () =>
      activeNotes
        .filter((n) => !n.last_opened_at)
        .sort((a, b) => b.updated_at.localeCompare(a.updated_at))
        .slice(0, 8),
    [activeNotes]
  );

  const dirtyCount = activeNotes.filter((n) => n.dirty).length;
  const trashCount = notes.filter((n) => n.is_deleted).length;

  const renderList = (items: NoteItem[], dateKey: "updated_at" | "last_opened_at", emptyText: string) => {
    if (items.length === 0) {
      return <div className="welcome-empty">{emptyText}</div>;
    }
    return (
      <ul className="welcome-list">
        {items.map((note) => {
          const kb = kbMap.get(note.kb_id);
          return (
            <li key={`${note.kb_id}:${note.note_id}`}>
              <button
                type="button"
                className="welcome-item-btn"
                onClick={() => onOpenNote(note.kb_id, note.note_id)}
              >
                <span className="welcome-item-title">
                  {note.title}
                  {kb?.is_read_only && <span className="badge-ro">只读</span>}
                </span>
                <span className="welcome-item-meta">
                  {kb?.name ?? note.kb_id} · {note[dateKey] || note.updated_at}
                </span>
              </button>
            </li>
          );
        })}
      </ul>
    );
  };

  return (
    <div className="welcome-pane">
      <div className="welcome-header">
        <div>
          <h1>欢迎使用 WizNote Next</h1>
          <p>跨个人库与共享群组汇总你最近编辑、最近阅读与尚未查看的文档。</p>
        </div>
        <button type="button" className="btn-primary" onClick={onCreatePersonalNote}>
          + 新建笔记
        </button>
      </div>

      <div className="welcome-stats">
        <div className="stat-card">
          <div className="stat-value">{activeNotes.length}</div>
          <div className="stat-label">有效文档</div>
        </div>
        <div className="stat-card">
          <div className="stat-value">{unreadNotes.length}</div>
          <div className="stat-label">未读文档</div>
        </div>
        <div className="stat-card">
          <div className="stat-value">{dirtyCount}</div>
          <div className="stat-label">待同步改动</div>
        </div>
        <div className="stat-card">
          <div className="stat-value">{trashCount}</div>
          <div className="stat-label">回收站</div>
        </div>
      </div>

      <div className="welcome-grid">
        <section className="welcome-card">
          <h2>近期编辑</h2>
          {renderList(recentEdited, "updated_at", "暂无近期编辑的文档")}
        </section>

        <section className="welcome-card">
          <h2>近期阅读</h2>
          {renderList(recentRead, "last_opened_at", "打开任意笔记后会自动记录到此处")}
        </section>

        <section className="welcome-card">
          <h2>未读文档</h2>
          {renderList(unreadNotes, "updated_at", "太好了，所有文档都已读过")}
        </section>

        <section className="welcome-card">
          <h2>待办与同步状态</h2>
          <div className="welcome-todo">
            {dirtyCount > 0 ? (
              <p>当前有 <strong>{dirtyCount}</strong> 篇本地修改待后台同步上传。</p>
            ) : (
              <p>暂无待办事项，所有本地改动均已同步。</p>
            )}
            <p className="welcome-hint">
              提示：点击任一未读文档会自动记录阅读时间并移入「近期阅读」。
            </p>
          </div>
        </section>
      </div>
    </div>
  );
}
