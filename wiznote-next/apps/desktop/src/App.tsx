import { useEffect, useMemo, useRef, useState } from "react";
import { CodeMirrorEditor, type CodeMirrorEditorHandle } from "./components/CodeMirrorEditor";
import { FolderTree } from "./components/FolderTree";
import { LoginModal } from "./components/LoginModal";
import { MarkdownToolbar } from "./components/MarkdownToolbar";
import { PendingOpsModal } from "./components/PendingOpsModal";
import { RevisionsModal } from "./components/RevisionsModal";
import { WelcomeView } from "./components/WelcomeView";
import { extractToc, extractWizMarkdownIfHtml, renderMarkdown, sanitizeLegacyHtml, toggleTaskCheckboxAtIndex } from "./markdown/renderer";
import { buildUtf8Zip } from "./utils/zipExport";
import {
  convertLegacyCopyRemote,
  createFolderRemote,
  createShareLink,
  deleteFolderRemote,
  deleteNoteRemote,
  deleteTagRemote,
  downloadResource,
  renameFolderRemote,
  discardPendingOp,
  fetchNote,
  fetchRevision,
  flushPendingOps,
  clearResourceCache,
  getAppVersion,
  getResourceCacheStats,
  getSavedSession,
  isTauriEnv,
  listFolders,
  listKbs,
  listNotes,
  listPendingOps,
  listRevisions,
  listSavedAccounts,
  listTags,
  loginAccount,
  logoutAccount,
  markNoteOpenedRemote,
  purgeNoteRemote,
  removeSavedAccount,
  resolveConflictRemote,
  restoreNoteRemote,
  revokeShareLink,
  retryPendingOp,
  saveNote,
  searchNotes,
  setNotePinned,
  switchSavedAccount,
  syncKb,
  uploadResource,
  upsertTagRemote,
  type AppVersionInfo,
  type FolderItem,
  type KnowledgeBase,
  type LoginPayload,
  type NoteItem,
  type PendingOpRecord,
  type ResourceCacheStats,
  type RevisionMeta,
  type SessionInfo,
  type SavedAccount,
  type ShareLinkInfo,
  type TagItem,
} from "./services/coreBridge";

const INITIAL_KBS: KnowledgeBase[] = [
  { kb_id: "personal-local", kind: "personal", name: "个人笔记", is_read_only: false },
  { kb_id: "group-infra-ro", kind: "group", name: "共享目录 · 团队架构", is_read_only: true },
];

const INITIAL_FOLDERS: FolderItem[] = [
  { kb_id: "personal-local", path: "/工作日志", name: "工作日志", parent_path: "/" },
  { kb_id: "personal-local", path: "/工作日志/2026", name: "2026", parent_path: "/工作日志" },
  { kb_id: "personal-local", path: "/工作日志/2026/12月", name: "12月", parent_path: "/工作日志/2026" },
  { kb_id: "personal-local", path: "/项目", name: "项目", parent_path: "/" },
  { kb_id: "personal-local", path: "/项目/WizNoteNext", name: "WizNoteNext", parent_path: "/项目" },
  { kb_id: "personal-local", path: "/历史迁移", name: "历史迁移", parent_path: "/" },
  { kb_id: "group-infra-ro", path: "/规范", name: "规范", parent_path: "/" },
  { kb_id: "group-infra-ro", path: "/规范/Markdown", name: "Markdown", parent_path: "/规范" },
  { kb_id: "group-infra-ro", path: "/部署手册", name: "部署手册", parent_path: "/" },
];

const INITIAL_TAGS: TagItem[] = [
  { kb_id: "personal-local", tag_id: "tag-ci", name: "CI/CD" },
  { kb_id: "personal-local", tag_id: "tag-arch", name: "架构" },
  { kb_id: "personal-local", tag_id: "tag-legacy", name: "历史迁移" },
  { kb_id: "group-infra-ro", tag_id: "tag-spec", name: "规范" },
];

const INITIAL_NOTES: NoteItem[] = [
  {
    kb_id: "personal-local",
    note_id: "note-daily-20261230",
    folder_path: "/工作日志/2026/12月",
    title: "2026年12月30日 交付内容",
    format: "md",
    updated_at: "2026-12-30 14:20",
    last_opened_at: "2026-12-31 09:40",
    tag_ids: ["tag-ci"],
    body: `# 2026年12月30日

交付内容

1. gi环境部署，迁移
   * ci
     http://172.16.0.99:8080/pa_lu/ci 转移到 http://172.16.0.99:8080/gpu-runtime/ci
   * source
     都转移到 http://172.16.0.99:8080/gpu-runtime 下，包括下面的仓库：
     * http://172.16.0.99:8080/pa_lu/common
     * http://172.16.0.99:8080/pa_lu/cuda-runtime

     已完成

1. 环境交付
   1. ci gate 交付
   1. ci build 交付
   1. ai review 交付
   1. ci test 没有交付

1. 文档更新。
`,
  },
  {
    kb_id: "personal-local",
    note_id: "note-arch-plan",
    folder_path: "/项目/WizNoteNext",
    title: "PC 客户端架构要点",
    format: "md",
    updated_at: "2026-12-31 11:38",
    last_opened_at: "2026-12-31 11:42",
    tag_ids: ["tag-arch"],
    body: `# WizNote Next 架构要点

- 桌面端：Tauri 2 + React + CodeMirror 6
- 核心层：Rust \`note-core\`（SQLite + FTS5 trigram + \`SyncAdapter\`）
- Android 端：保留现有 Kotlin/Compose UI，后期通过 UniFFI 复用 \`NoteCoreFacade\`
`,
  },
  {
    kb_id: "personal-local",
    note_id: "note-legacy-html",
    folder_path: "/历史迁移",
    title: "旧版网页剪藏（只读保护示例）",
    format: "html_legacy",
    updated_at: "2026-11-18 09:15",
    tag_ids: ["tag-legacy"],
    body: `<h1>旧版 HTML 笔记</h1><p>为防止 HTML → Markdown → HTML 有损回写破坏原有表格和样式，该笔记默认只读。</p>`,
  },
  {
    kb_id: "personal-local",
    note_id: "note-trash-sample",
    folder_path: "/工作日志",
    title: "已删除草稿示例（回收站）",
    format: "md",
    updated_at: "2026-12-19 18:00",
    tag_ids: [],
    is_deleted: true,
    body: `# 旧草稿\n\n可在回收站中一键恢复到原目录。`,
  },
  {
    kb_id: "group-infra-ro",
    note_id: "note-group-spec",
    folder_path: "/规范/Markdown",
    title: "共享群组：Markdown 渲染约定",
    format: "md",
    updated_at: "2026-12-28 17:40",
    tag_ids: ["tag-spec"],
    body: `# 共享规范

- 当前群组为只读（\`userGroup >= 1000\` 且非 Owner）。
- UI 与 \`NoteCoreFacade\` 双层拦截写入请求。
`,
  },
  {
    kb_id: "group-infra-ro",
    note_id: "note-group-deploy",
    folder_path: "/部署手册",
    title: "Docker wizserver 自签证书说明",
    format: "md",
    updated_at: "2026-12-20 10:05",
    last_opened_at: "2026-12-29 16:10",
    tag_ids: ["tag-spec"],
    body: `# 自签证书配置

- 登录窗口已支持自定义 CA（PEM）或 SHA-256 指纹 Pinning。
- 所有请求统一经 Rust Core 发起，避免 WebView 弹窗报错。
`,
  },
];

type NavFilter =
  | { kind: "folder"; path: string }
  | { kind: "tag"; tagId: string }
  | { kind: "trash" };

function nowStamp(): string {
  const d = new Date();
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

export function App() {
  const [session, setSession] = useState<SessionInfo>({
    accountId: "offline-preview",
    serverUrl: "离线演示模式",
    userId: "未登录（预览）",
    isOfflineDemo: true,
  });
  const [showLogin, setShowLogin] = useState(false);
  const [showAccounts, setShowAccounts] = useState(false);
  const [savedAccounts, setSavedAccounts] = useState<SavedAccount[]>([]);
  const [showWelcome, setShowWelcome] = useState(true);
  const [kbs, setKbs] = useState<KnowledgeBase[]>(INITIAL_KBS);
  const [folders, setFolders] = useState<FolderItem[]>(INITIAL_FOLDERS);
  const [tags, setTags] = useState<TagItem[]>(INITIAL_TAGS);
  const [notes, setNotes] = useState<NoteItem[]>(INITIAL_NOTES);
  const [activeKbId, setActiveKbId] = useState<string>(INITIAL_KBS[0].kb_id);
  const [filter, setFilter] = useState<NavFilter>({ kind: "folder", path: "" });
  const [activeNoteId, setActiveNoteId] = useState<string>(INITIAL_NOTES[0].note_id);
  const [searchQuery, setSearchQuery] = useState<string>("");
  const [sortBy, setSortBy] = useState<"updated" | "title">("updated");
  const pinnedStorageKey = (accountId: string) =>
    `wiznote_next_pinned_notes::${accountId || "offline-preview"}`;

  const loadLocalPins = (accountId: string): Set<string> => {
    try {
      const raw = window.localStorage.getItem(pinnedStorageKey(accountId));
      return raw ? new Set(JSON.parse(raw) as string[]) : new Set();
    } catch {
      return new Set();
    }
  };

  const [pinnedKeys, setPinnedKeys] = useState<Set<string>>(() =>
    loadLocalPins("offline-preview")
  );
  const [titleDraft, setTitleDraft] = useState<string>("");
  const [darkMode, setDarkMode] = useState<boolean>(() => {
    try {
      return window.localStorage.getItem("wiznote_next_theme") === "dark";
    } catch {
      return false;
    }
  });
  const [previewFontSize, setPreviewFontSize] = useState<number>(() => {
    try {
      const v = Number(window.localStorage.getItem("wiznote_next_font_size") || "15");
      return Number.isFinite(v) ? Math.min(22, Math.max(12, v)) : 15;
    } catch {
      return 15;
    }
  });
  const [showQuickOpen, setShowQuickOpen] = useState<boolean>(false);
  const [quickOpenQuery, setQuickOpenQuery] = useState<string>("");
  const [authExpired, setAuthExpired] = useState<boolean>(false);
  const [showLegacySource, setShowLegacySource] = useState<boolean>(false);
  const [openTabs, setOpenTabs] = useState<Array<{ kb_id: string; note_id: string; title: string }>>([]);
  const [sideTab, setSideTab] = useState<"toc" | "backlinks">("toc");
  const searchInputRef = useRef<HTMLInputElement | null>(null);
  const importInputRef = useRef<HTMLInputElement | null>(null);
  const editorRef = useRef<CodeMirrorEditorHandle | null>(null);
  const previewRef = useRef<HTMLDivElement | null>(null);
  const ignorePreviewScrollRef = useRef<boolean>(false);
  const [resolvedResUrls, setResolvedResUrls] = useState<Record<string, string>>({});
  const fetchingResRef = useRef<Set<string>>(new Set());
  const [breaks, setBreaks] = useState<boolean>(true);
  const [viewMode, setViewMode] = useState<"split" | "edit" | "preview">("split");
  const [isSyncing, setIsSyncing] = useState(false);
  const [pendingOpsCount, setPendingOpsCount] = useState(0);
  const [pendingOpsList, setPendingOpsList] = useState<PendingOpRecord[]>([]);
  const [showPendingOps, setShowPendingOps] = useState(false);
  const [showToc, setShowToc] = useState(false);
  const [showRevisions, setShowRevisions] = useState(false);
  const [revisions, setRevisions] = useState<RevisionMeta[]>([]);
  const [revisionsLoading, setRevisionsLoading] = useState(false);
  const [selectedRevId, setSelectedRevId] = useState<string | null>(null);
  const [revPreviewBody, setRevPreviewBody] = useState("");
  const [showShareModal, setShowShareModal] = useState(false);
  const [sharePassword, setSharePassword] = useState("");
  const [shareExpireDays, setShareExpireDays] = useState("");
  const [shareLoading, setShareLoading] = useState(false);
  const [shareResult, setShareResult] = useState<ShareLinkInfo | null>(null);
  const [shareError, setShareError] = useState<string | null>(null);
  const [appVersion, setAppVersion] = useState<AppVersionInfo | null>(null);
  const [showVersionModal, setShowVersionModal] = useState(false);
  const [resourceCacheStats, setResourceCacheStats] = useState<ResourceCacheStats>({ file_count: 0, total_bytes: 0 });
  const [syncMessage, setSyncMessage] = useState<string>("");
  const [ftsHitIds, setFtsHitIds] = useState<Set<string> | null>(null);
  const saveTimersRef = useRef<Map<string, { timer: number; flush: () => Promise<void> }>>(new Map());
  const notesRef = useRef<NoteItem[]>(notes);
  notesRef.current = notes;

  const isConnected = !session.isOfflineDemo && isTauriEnv();
  const personalKbId = kbs.find((k) => k.kind === "personal")?.kb_id ?? activeKbId;

  const activeKb = kbs.find((k) => k.kb_id === activeKbId) ?? kbs[0];
  const kbFolders = useMemo(
    () => folders.filter((f) => f.kb_id === activeKbId),
    [folders, activeKbId]
  );
  const kbTags = useMemo(
    () => tags.filter((t) => t.kb_id === activeKbId),
    [tags, activeKbId]
  );
  const kbNotesActive = useMemo(
    () => notes.filter((n) => n.kb_id === activeKbId && !n.is_deleted),
    [notes, activeKbId]
  );
  const kbNotesTrash = useMemo(
    () => notes.filter((n) => n.kb_id === activeKbId && n.is_deleted),
    [notes, activeKbId]
  );

  const visibleNotes = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    const base = filter.kind === "trash" ? kbNotesTrash : kbNotesActive;
    return base.filter((n) => {
      if (filter.kind === "folder" && filter.path) {
        if (
          n.folder_path !== filter.path &&
          !n.folder_path.startsWith(`${filter.path}/`)
        ) {
          return false;
        }
      } else if (filter.kind === "tag") {
        if (!n.tag_ids.includes(filter.tagId)) return false;
      }
      if (!q) return true;
      if (isConnected && filter.kind !== "trash" && ftsHitIds !== null) {
        return ftsHitIds.has(n.note_id);
      }
      return (
        n.title.toLowerCase().includes(q) ||
        n.body.toLowerCase().includes(q) ||
        n.folder_path.toLowerCase().includes(q)
      );
    }).sort((a, b) => {
      const ap = a.is_pinned || pinnedKeys.has(`${a.kb_id}:${a.note_id}`) ? 1 : 0;
      const bp = b.is_pinned || pinnedKeys.has(`${b.kb_id}:${b.note_id}`) ? 1 : 0;
      if (ap !== bp) return bp - ap;
      if (sortBy === "title") {
        return a.title.localeCompare(b.title, "zh-CN");
      }
      return (b.updated_at || "").localeCompare(a.updated_at || "");
    });
  }, [kbNotesActive, kbNotesTrash, filter, searchQuery, isConnected, ftsHitIds, sortBy, pinnedKeys]);

  const activeNote =
    visibleNotes.find((n) => n.note_id === activeNoteId) ?? visibleNotes[0];

  const isReadOnly =
    activeKb.is_read_only ||
    !activeNote ||
    Boolean(activeNote.is_deleted) ||
    activeNote.format === "html_legacy";

  const previewHtml = useMemo(() => {
    if (!activeNote) return "";
    if (activeNote.format === "html_legacy") {
      return sanitizeLegacyHtml(activeNote.body);
    }
    return renderMarkdown(activeNote.body, { breaks });
  }, [activeNote, breaks]);

  const tocItems = useMemo(() => {
    if (!activeNote || activeNote.format !== "md") return [];
    return extractToc(extractWizMarkdownIfHtml(activeNote.body));
  }, [activeNote]);

  const noteStats = useMemo(() => {
    if (!activeNote) return { chars: 0, words: 0, readMinutes: 0 };
    const text =
      activeNote.format === "md"
        ? extractWizMarkdownIfHtml(activeNote.body)
        : activeNote.body.replace(/<[^>]+>/g, " ");
    const chars = text.replace(/\s+/g, "").length;
    const cjkCount = (text.match(/[\u4e00-\u9fff]/g) || []).length;
    const latinWords = (text.replace(/[\u4e00-\u9fff]/g, " ").match(/[A-Za-z0-9_]+/g) || []).length;
    const words = cjkCount + latinWords;
    const readMinutes = Math.max(1, Math.ceil(words / 300));
    return { chars, words, readMinutes };
  }, [activeNote]);

  const backlinks = useMemo(() => {
    if (!activeNote) return [] as NoteItem[];
    const titleBase = activeNote.title.trim().toLowerCase().replace(/\.md$/i, "");
    const idNeedle = activeNote.note_id;
    return notes.filter((n) => {
      if (n.is_deleted || n.kb_id !== activeNote.kb_id || n.note_id === activeNote.note_id) {
        return false;
      }
      const body = n.body || "";
      if (idNeedle && body.includes(idNeedle)) return true;
      if (!titleBase) return false;
      const re = /\[\[([^\]\n]+)]]/g;
      let m: RegExpExecArray | null;
      while ((m = re.exec(body)) !== null) {
        const rawRef = m[1].split("|")[0].split("#")[0].trim();
        const leaf = rawRef.includes("/") ? rawRef.slice(rawRef.lastIndexOf("/") + 1) : rawRef;
        const ref = leaf.trim().toLowerCase().replace(/\.md$/i, "");
        if (ref === titleBase) return true;
      }
      return false;
    });
  }, [activeNote, notes]);

  useEffect(() => {
    setTitleDraft(activeNote?.title ?? "");
    setShowLegacySource(false);
    if (!activeNote) return;
    setOpenTabs((prev) => {
      const idx = prev.findIndex(
        (t) => t.kb_id === activeNote.kb_id && t.note_id === activeNote.note_id
      );
      if (idx >= 0) {
        if (prev[idx].title === activeNote.title) return prev;
        const next = prev.slice();
        next[idx] = { ...next[idx], title: activeNote.title };
        return next;
      }
      const next = [...prev, { kb_id: activeNote.kb_id, note_id: activeNote.note_id, title: activeNote.title }];
      return next.length > 12 ? next.slice(next.length - 12) : next;
    });
  }, [activeNote?.kb_id, activeNote?.note_id, activeNote?.title]);

  useEffect(() => {
    document.documentElement.setAttribute("data-theme", darkMode ? "dark" : "light");
    try {
      window.localStorage.setItem("wiznote_next_theme", darkMode ? "dark" : "light");
    } catch {
      // ignore
    }
  }, [darkMode]);

  useEffect(() => {
    try {
      window.localStorage.setItem("wiznote_next_font_size", String(previewFontSize));
    } catch {
      // ignore
    }
  }, [previewFontSize]);

  useEffect(() => {
    if (!isConnected) return;
    const id = window.setInterval(() => {
      if (!isSyncing) {
        void handleSyncActiveKb();
      }
    }, 5 * 60 * 1000);
    return () => window.clearInterval(id);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [isConnected, activeKbId, isSyncing]);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const mod = e.ctrlKey || e.metaKey;
      if (!mod) return;
      const key = e.key.toLowerCase();
      if (key === "s") {
        e.preventDefault();
        if (isConnected) {
          void handleSyncActiveKb();
        } else {
          setSyncMessage("已保存到本地");
        }
      } else if (key === "k" || (key === "p" && !e.shiftKey)) {
        e.preventDefault();
        setShowQuickOpen(true);
        setQuickOpenQuery("");
      } else if (key === "f" && e.shiftKey) {
        e.preventDefault();
        searchInputRef.current?.focus();
      } else if (e.key === "/") {
        e.preventDefault();
        setViewMode((prev) =>
          prev === "edit" ? "split" : prev === "split" ? "preview" : "edit"
        );
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [isConnected, activeKbId]);

  useEffect(() => {
    if (!isConnected || !activeNote || !previewHtml) return;
    const matches = Array.from(previewHtml.matchAll(/index_files\/([^"')\s?#<>]+)/gi));
    const names = Array.from(new Set(matches.map((m) => m[1]).filter(Boolean)));
    for (const name of names) {
      const key = `${activeNote.kb_id}:${activeNote.note_id}:${name}`;
      if (resolvedResUrls[key] || fetchingResRef.current.has(key)) continue;
      fetchingResRef.current.add(key);
      void downloadResource(activeNote.kb_id, activeNote.note_id, decodeURIComponent(name))
        .then((bytes) => {
          const ext = name.split(".").pop()?.toLowerCase() ?? "";
          const mime =
            ext === "jpg" || ext === "jpeg"
              ? "image/jpeg"
              : ext === "gif"
                ? "image/gif"
                : ext === "webp"
                  ? "image/webp"
                  : ext === "svg"
                    ? "image/svg+xml"
                    : "image/png";
          const blob = new Blob([new Uint8Array(bytes)], { type: mime });
          const url = URL.createObjectURL(blob);
          setResolvedResUrls((prev) => ({ ...prev, [key]: url }));
        })
        .catch(() => {
          // leave unresolved image silently if remote missing
        })
        .finally(() => {
          fetchingResRef.current.delete(key);
        });
    }
  }, [isConnected, activeNote, previewHtml, resolvedResUrls]);

  const renderedPreviewHtml = useMemo(() => {
    if (!activeNote || !previewHtml) return previewHtml;
    return previewHtml.replace(
      /index_files\/([^"')\s?#<>]+)/gi,
      (full, name) => {
        const key = `${activeNote.kb_id}:${activeNote.note_id}:${name}`;
        return resolvedResUrls[key] ?? full;
      }
    );
  }, [activeNote, previewHtml, resolvedResUrls]);

  const activeFilterLabel = useMemo(() => {
    if (filter.kind === "trash") return "回收站";
    if (filter.kind === "tag") {
      const t = kbTags.find((x) => x.tag_id === filter.tagId);
      return `标签：${t?.name ?? filter.tagId}`;
    }
    return filter.path || "全部笔记";
  }, [filter, kbTags]);

  useEffect(() => {
    const q = searchQuery.trim();
    if (!isConnected || !q || filter.kind === "trash") {
      setFtsHitIds(null);
      return;
    }
    let cancelled = false;
    const timer = window.setTimeout(() => {
      void searchNotes(activeKbId, q)
        .then((hits) => {
          if (!cancelled) {
            setFtsHitIds(new Set(hits.map((h) => h.note_id)));
          }
        })
        .catch(() => {
          if (!cancelled) setFtsHitIds(null);
        });
    }, 180);
    return () => {
      cancelled = true;
      window.clearTimeout(timer);
    };
  }, [isConnected, activeKbId, searchQuery, filter.kind]);

  useEffect(() => {
    if (!showVersionModal || !isTauriEnv()) return;
    void getResourceCacheStats()
      .then((st) => setResourceCacheStats(st))
      .catch(() => {});
  }, [showVersionModal]);

  const formatCacheBytes = (bytes: number): string => {
    if (bytes < 1024) return `${bytes} B`;
    if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
    return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
  };

  const clearAccountTransientState = (nextAccountId: string) => {
    setOpenTabs([]);
    setSearchQuery("");
    setFtsHitIds(null);
    setPendingOpsCount(0);
    setPendingOpsList([]);
    setAuthExpired(false);
    setShowLegacySource(false);
    setPinnedKeys(loadLocalPins(nextAccountId));
    setResolvedResUrls((prev) => {
      Object.values(prev).forEach((u) => {
        if (u.startsWith("blob:")) URL.revokeObjectURL(u);
      });
      return {};
    });
    fetchingResRef.current.clear();
  };

  const bootstrapConnectedSession = async (nextSession: SessionInfo) => {
    clearAccountTransientState(nextSession.accountId);
    setSession(nextSession);
    setShowLogin(false);
    setIsSyncing(true);
    setSyncMessage("正在加载知识库…");
    try {
      const remoteKbs = await listKbs();
      if (remoteKbs.length > 0) {
        setKbs(remoteKbs);
        const firstKb = remoteKbs[0].kb_id;
        setActiveKbId(firstKb);
        setFilter({ kind: "folder", path: "" });
        const report = await syncKb(firstKb);
        const loadedNotes = await refreshKbFromCore(firstKb);
        setFolders((prev) => prev.filter((f) => f.kb_id === firstKb));
        setTags((prev) => prev.filter((t) => t.kb_id === firstKb));
        setNotes(loadedNotes);
        const ops = await listPendingOps().catch(() => []);
        setPendingOpsCount(ops.length);
        if (loadedNotes.length > 0) {
          const firstNoteId = loadedNotes[0].note_id;
          setActiveNoteId(firstNoteId);
          void fetchNote(firstKb, firstNoteId)
            .then((fetched) => {
              if (fetched) {
                setNotes((prev) =>
                  prev.map((n) =>
                    n.kb_id === firstKb && n.note_id === firstNoteId ? fetched : n
                  )
                );
              }
            })
            .catch(() => {});
        } else {
          setActiveNoteId("");
        }
        setShowWelcome(loadedNotes.length === 0);
        const baseMsg = report
          ? `已登录并同步：${loadedNotes.length} 篇笔记`
          : "已登录";
        setSyncMessage(
          nextSession.persistenceWarning
            ? `${baseMsg}（注意：${nextSession.persistenceWarning}）`
            : baseMsg
        );
      } else {
        setKbs([]);
        setFolders([]);
        setTags([]);
        setNotes([]);
        setActiveNoteId("");
        setSyncMessage(
          nextSession.persistenceWarning
            ? `已登录，但未返回知识库（注意：${nextSession.persistenceWarning}）`
            : "已登录，但未返回知识库"
        );
      }
    } catch (err) {
      const msg = typeof err === "string" ? err : err instanceof Error ? err.message : "未知错误";
      if (/\b301\b|invalid token|not logged in/i.test(msg)) setAuthExpired(true);
      setSyncMessage(`初始同步失败：${msg}`);
    } finally {
      setIsSyncing(false);
    }
  };

  useEffect(() => {
    void getAppVersion().then(setAppVersion).catch(() => {});
    if (isTauriEnv()) {
      void listSavedAccounts().then(setSavedAccounts).catch(() => {});
      void getSavedSession()
        .then((saved) => {
          if (saved && !saved.isOfflineDemo) {
            void bootstrapConnectedSession(saved);
          } else {
            setShowLogin(true);
          }
        })
        .catch(() => setShowLogin(true));
    }
    return () => {
      for (const entry of saveTimersRef.current.values()) {
        window.clearTimeout(entry.timer);
        entry.flush();
      }
      saveTimersRef.current.clear();
    };
  }, []);

  const refreshKbFromCore = async (kbId: string) => {
    const [nextFolders, nextTags, nextNotes, ops] = await Promise.all([
      listFolders(kbId),
      listTags(kbId),
      listNotes(kbId, true),
      listPendingOps(),
    ]);
    setFolders((prev) => [
      ...prev.filter((f) => f.kb_id !== kbId),
      ...nextFolders,
    ]);
    setTags((prev) => [...prev.filter((t) => t.kb_id !== kbId), ...nextTags]);
    setNotes((prev) => [...prev.filter((n) => n.kb_id !== kbId), ...nextNotes]);
    setPendingOpsCount(ops.length);
    return nextNotes;
  };

  const flushAllPendingSaves = async () => {
    const entries = Array.from(saveTimersRef.current.values());
    saveTimersRef.current.clear();
    for (const entry of entries) {
      window.clearTimeout(entry.timer);
    }
    if (entries.length > 0) {
      await Promise.allSettled(entries.map((entry) => entry.flush()));
    }
  };

  const handleSyncActiveKb = async (targetKbId?: string) => {
    if (!isConnected) return;
    const kbId = targetKbId ?? activeKbId;
    setIsSyncing(true);
    setSyncMessage("");
    try {
      await flushAllPendingSaves();
      const report = await syncKb(kbId);
      const nextNotes = await refreshKbFromCore(kbId);
      const conflicts = nextNotes.filter((n) => n.conflict_of && !n.is_deleted);
      if (report) {
        setSyncMessage(
          conflicts.length > 0
            ? `同步完成：已上传 ${report.ops_flushed}，有 ${conflicts.length} 份冲突副本。请选择保留本地、采用远端或两个都留。`
            : `同步完成：目录 ${report.folders_updated}，笔记 ${report.notes_updated}，已上传 ${report.ops_flushed}`
        );
      }
      if (conflicts.length > 0) {
        setFilter({ kind: "folder", path: "" });
        setShowWelcome(false);
        setActiveNoteId(conflicts[0].note_id);
      } else if (!activeNoteId && nextNotes.length > 0) {
        setActiveNoteId(nextNotes[0].note_id);
      }
    } catch (err) {
      setSyncMessage(`同步失败：${typeof err === "string" ? err : err instanceof Error ? err.message : "未知错误"}`);
    } finally {
      setIsSyncing(false);
    }
  };

  const markOpened = (kbId: string, noteId: string) => {
    const ts = nowStamp();
    setNotes((prev) =>
      prev.map((n) =>
        n.kb_id === kbId && n.note_id === noteId
          ? { ...n, last_opened_at: ts }
          : n
      )
    );
    if (isConnected) {
      void markNoteOpenedRemote(kbId, noteId);
    }
  };

  const handleOpenNote = async (kbId: string, noteId: string, resetFilter = false) => {
    if (kbId !== activeKbId || resetFilter) {
      setActiveKbId(kbId);
      setFilter({ kind: "folder", path: "" });
    }
    setActiveNoteId(noteId);
    setShowWelcome(false);
    markOpened(kbId, noteId);
    if (isConnected) {
      try {
        const fetched = await fetchNote(kbId, noteId);
        if (fetched) {
          setNotes((prev) =>
            prev.map((n) =>
              n.kb_id === kbId && n.note_id === noteId ? fetched : n
            )
          );
        }
      } catch (err) {
        setSyncMessage(`拉取正文失败：${typeof err === "string" ? err : err instanceof Error ? err.message : "离线"}`);
      }
    }
  };

  const handleLogin = async (payload: LoginPayload) => {
    const nextSession = await loginAccount(payload);
    if (!nextSession.isOfflineDemo && isTauriEnv()) {
      await bootstrapConnectedSession(nextSession);
      refreshSavedAccounts();
    } else {
      setSession(nextSession);
      setShowLogin(false);
    }
  };

  const handleLogout = async () => {
    await logoutAccount();
    clearAccountTransientState("offline-preview");
    setSession({
      accountId: "offline-preview",
      serverUrl: "离线演示模式",
      userId: "未登录（预览）",
      isOfflineDemo: true,
    });
    setKbs(INITIAL_KBS);
    setFolders(INITIAL_FOLDERS);
    setTags(INITIAL_TAGS);
    setNotes(INITIAL_NOTES);
    setActiveKbId(INITIAL_KBS[0].kb_id);
    setActiveNoteId(INITIAL_NOTES[0].note_id);
    setPendingOpsCount(0);
    setSyncMessage("已退出登录");
    setShowLogin(true);
  };

  const persistNoteMeta = (next: NoteItem) => {
    setNotes((prev) =>
      prev.map((n) =>
        n.kb_id === next.kb_id && n.note_id === next.note_id ? next : n
      )
    );
    if (isConnected) {
      void saveNote({
        kb_id: next.kb_id,
        note_id: next.note_id,
        folder_path: next.folder_path,
        title: next.title,
        body: next.body,
        tag_ids: next.tag_ids,
      })
        .then((saved) => {
          if (saved) {
            setNotes((prev) =>
              prev.map((n) =>
                n.kb_id === saved.kb_id && n.note_id === saved.note_id ? saved : n
              )
            );
          }
          setSyncMessage("已保存（待同步）");
        })
        .catch((err) => setSyncMessage(`保存失败：${String(err)}`));
    }
  };

  const handleRenameNoteTitle = (rawTitle: string) => {
    if (!activeNote || isReadOnly) return;
    const clean = rawTitle.trim();
    if (!clean || clean === activeNote.title) {
      setTitleDraft(activeNote.title);
      return;
    }
    persistNoteMeta({ ...activeNote, title: clean, dirty: true });
  };

  const handleMoveNoteFolder = (newFolderPath: string) => {
    if (!activeNote || isReadOnly || newFolderPath === activeNote.folder_path) return;
    persistNoteMeta({ ...activeNote, folder_path: newFolderPath, dirty: true });
  };

  const noteIsPinned = (note: NoteItem) =>
    Boolean(note.is_pinned) || pinnedKeys.has(`${note.kb_id}:${note.note_id}`);

  const writeLocalPin = (key: string, pinned: boolean) => {
    setPinnedKeys((prev) => {
      const updated = new Set(prev);
      if (pinned) updated.add(key);
      else updated.delete(key);
      try {
        window.localStorage.setItem(
          pinnedStorageKey(session.accountId),
          JSON.stringify(Array.from(updated))
        );
      } catch {
        // ignore storage errors
      }
      return updated;
    });
  };

  const handleTogglePin = () => {
    if (!activeNote) return;
    const key = `${activeNote.kb_id}:${activeNote.note_id}`;
    const next = !noteIsPinned(activeNote);
    if (isConnected) {
      void setNotePinned(activeNote.kb_id, activeNote.note_id, next)
        .then((saved) => {
          if (!saved) return;
          writeLocalPin(key, Boolean(saved.is_pinned));
          setNotes((prev) =>
            prev.map((n) =>
              n.kb_id === saved.kb_id && n.note_id === saved.note_id ? { ...n, ...saved } : n
            )
          );
        })
        .catch((err) => setSyncMessage(`置顶失败：${String(err)}`));
      return;
    }
    writeLocalPin(key, next);
  };

  const handleResolveConflict = (action: "keep_local" | "keep_remote" | "keep_both") => {
    if (!activeNote?.conflict_of || !isConnected) return;
    const copyKbId = activeNote.kb_id;
    const copyNoteId = activeNote.note_id;
    void resolveConflictRemote(copyKbId, copyNoteId, action)
      .then(async (focused) => {
        if (action === "keep_local" || action === "keep_remote") {
          setOpenTabs((prev) =>
            prev.filter((t) => !(t.kb_id === copyKbId && t.note_id === copyNoteId))
          );
        }
        await flushPendingOps().catch(() => {});
        const [loaded, ops] = await Promise.all([
          listNotes(copyKbId, true),
          listPendingOps().catch(() => []),
        ]);
        setPendingOpsCount(ops.length);
        setNotes((prev) => [...prev.filter((n) => n.kb_id !== copyKbId), ...loaded]);
        if (focused) {
          setActiveNoteId(focused.note_id);
          setActiveKbId(focused.kb_id);
        }
        setSyncMessage(
          action === "keep_local" ? "已保留本地版本并同步" : action === "keep_remote" ? "已采用远端版本" : "两份笔记都保留"
        );
      })
      .catch((err) => setSyncMessage(`处理冲突失败：${String(err)}`));
  };

  const refreshSavedAccounts = () => {
    if (!isTauriEnv()) return;
    void listSavedAccounts().then(setSavedAccounts).catch(() => {});
  };

  const handleSwitchAccount = async (accountId: string) => {
    const next = await switchSavedAccount(accountId);
    setShowAccounts(false);
    await bootstrapConnectedSession(next);
    refreshSavedAccounts();
  };

  const handleRemoveSavedAccount = async (accountId: string) => {
    await removeSavedAccount(accountId);
    refreshSavedAccounts();
    if (session.accountId === accountId) {
      await handleLogout();
    }
  };

  const handleRenameFolder = (oldPath: string, newPath: string) => {
    if (activeKb.is_read_only) return;
    setFolders((prev) =>
      prev.map((f) => {
        if (f.kb_id !== activeKbId) return f;
        if (f.path === oldPath) return { ...f, path: newPath };
        if (f.path.startsWith(`${oldPath}/`)) {
          return { ...f, path: newPath + f.path.slice(oldPath.length) };
        }
        return f;
      })
    );
    setNotes((prev) =>
      prev.map((n) => {
        if (n.kb_id !== activeKbId) return n;
        if (n.folder_path === oldPath) return { ...n, folder_path: newPath };
        if (n.folder_path.startsWith(`${oldPath}/`)) {
          return { ...n, folder_path: newPath + n.folder_path.slice(oldPath.length) };
        }
        return n;
      })
    );
    if (filter.kind === "folder" && (filter.path === oldPath || filter.path.startsWith(`${oldPath}/`))) {
      setFilter({ kind: "folder", path: newPath + filter.path.slice(oldPath.length) });
    }
    if (isConnected) {
      void renameFolderRemote(activeKbId, oldPath, newPath)
        .then(() => setSyncMessage(`已重命名目录：${newPath}`))
        .catch((err) => setSyncMessage(`重命名目录失败：${String(err)}`));
    }
  };

  const handleDeleteFolder = (path: string) => {
    if (activeKb.is_read_only) return;
    setFolders((prev) =>
      prev.filter(
        (f) => f.kb_id !== activeKbId || (f.path !== path && !f.path.startsWith(`${path}/`))
      )
    );
    if (filter.kind === "folder" && (filter.path === path || filter.path.startsWith(`${path}/`))) {
      setFilter({ kind: "folder", path: "" });
    }
    if (isConnected) {
      void deleteFolderRemote(activeKbId, path)
        .then(() => setSyncMessage(`已删除目录：${path}`))
        .catch((err) => setSyncMessage(`删除目录失败：${String(err)}`));
    }
  };

  const handleCreateTag = () => {
    if (activeKb.is_read_only) return;
    const name = window.prompt("新建标签名称：")?.trim();
    if (!name) return;
    if (isConnected) {
      void upsertTagRemote(activeKbId, { name })
        .then((created) => {
          if (created) {
            setTags((prev) => [...prev, created]);
            setSyncMessage(`已新建标签：#${created.name}`);
          }
        })
        .catch((err) => setSyncMessage(`新建标签失败：${String(err)}`));
    } else {
      const tag: TagItem = { kb_id: activeKbId, tag_id: `tag-${Date.now()}`, name };
      setTags((prev) => [...prev, tag]);
    }
  };

  const handleDeleteTag = (tagId: string, name: string) => {
    if (activeKb.is_read_only) return;
    if (!window.confirm(`确定删除标签「#${name}」吗？`)) return;
    setTags((prev) => prev.filter((t) => !(t.kb_id === activeKbId && t.tag_id === tagId)));
    setNotes((prev) =>
      prev.map((n) =>
        n.kb_id === activeKbId
          ? { ...n, tag_ids: n.tag_ids.filter((id) => id !== tagId) }
          : n
      )
    );
    if (filter.kind === "tag" && filter.tagId === tagId) {
      setFilter({ kind: "folder", path: "" });
    }
    if (isConnected) {
      void deleteTagRemote(activeKbId, tagId)
        .then(() => setSyncMessage(`已删除标签：#${name}`))
        .catch((err) => setSyncMessage(`删除标签失败：${String(err)}`));
    }
  };

  const handleAddTagToNote = (tagId: string) => {
    if (!activeNote || isReadOnly || !tagId || activeNote.tag_ids.includes(tagId)) return;
    persistNoteMeta({
      ...activeNote,
      tag_ids: [...activeNote.tag_ids, tagId],
      dirty: true,
    });
  };

  const handleRemoveTagFromNote = (tagId: string) => {
    if (!activeNote || isReadOnly) return;
    persistNoteMeta({
      ...activeNote,
      tag_ids: activeNote.tag_ids.filter((id) => id !== tagId),
      dirty: true,
    });
  };

  const handleUploadImageFile = (file: File) => {
    if (!activeNote || isReadOnly) return;
    const rawExt = (file.name.split(".").pop() || file.type.split("/")[1] || "png")
      .toLowerCase()
      .replace(/[^a-z0-9]/g, "");
    const ext = rawExt === "jpeg" ? "jpg" : rawExt || "png";
    const now = new Date();
    const pad = (n: number) => String(n).padStart(2, "0");
    const ts = `${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}_${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())}`;
    const rand = Math.random().toString(16).slice(2, 8);
    const filename = `img_${ts}_${rand}.${ext}`;
    const mimeType = file.type || `image/${ext === "jpg" ? "jpeg" : ext}`;

    const insertRef = (name: string) => {
      const mdImg = `\n![${name}](index_files/${name})\n`;
      if (editorRef.current) editorRef.current.insertTextAtCursor(mdImg);
      else handleBodyChange(activeNote.body + mdImg);
    };

    const localBlobUrl = URL.createObjectURL(file);
    setResolvedResUrls((prev) => ({
      ...prev,
      [`${activeNote.kb_id}:${activeNote.note_id}:${filename}`]: localBlobUrl,
    }));

    if (!isConnected) {
      insertRef(filename);
      setSyncMessage(`已插入本地图片：${filename}`);
      return;
    }

    void file.arrayBuffer().then((buf) => {
      const bytes = Array.from(new Uint8Array(buf));
      return uploadResource(activeNote.kb_id, activeNote.note_id, filename, mimeType, bytes);
    })
      .then((res) => {
        const finalName = res?.name || filename;
        if (finalName !== filename) {
          setResolvedResUrls((prev) => ({
            ...prev,
            [`${activeNote.kb_id}:${activeNote.note_id}:${finalName}`]: localBlobUrl,
          }));
        }
        insertRef(finalName);
        setSyncMessage(`图片已上传：${finalName}`);
      })
      .catch((err) => setSyncMessage(`图片上传失败：${String(err)}`));
  };

  const activeAttachments = useMemo(() => {
    if (!activeNote) return [] as string[];
    const matches = Array.from(activeNote.body.matchAll(/index_files\/([^"')\s?#<>]+)/gi));
    const names = Array.from(new Set(matches.map((m) => m[1]).filter(Boolean)));
    return names.filter((name) => !/\.(png|jpe?g|gif|webp|svg|bmp)$/i.test(name));
  }, [activeNote]);

  const handleUploadAttachmentFile = (file: File) => {
    if (!activeNote || isReadOnly) return;
    if (file.size > 20 * 1024 * 1024) {
      setSyncMessage("附件超过 20MB 上限，暂不支持直接上传");
      return;
    }
    const safeBase = file.name.replace(/[^a-zA-Z0-9._-]/g, "_");
    const filename = safeBase || `att_${Date.now()}.bin`;
    const mimeType = file.type || "application/octet-stream";
    const insertLink = (name: string) => {
      const mdLink = `\n[${file.name}](index_files/${name})\n`;
      if (editorRef.current) editorRef.current.insertTextAtCursor(mdLink);
      else handleBodyChange(activeNote.body + mdLink);
    };
    if (!isConnected) {
      insertLink(filename);
      setSyncMessage(`已插入本地附件链接：${filename}`);
      return;
    }
    void file.arrayBuffer()
      .then((buf) => uploadResource(activeNote.kb_id, activeNote.note_id, filename, mimeType, Array.from(new Uint8Array(buf))))
      .then((res) => {
        insertLink(res?.name || filename);
        setSyncMessage(`附件已上传：${res?.name || filename}`);
      })
      .catch((err) => setSyncMessage(`附件上传失败：${String(err)}`));
  };

  const handleDownloadAttachment = (name: string) => {
    if (!activeNote || !isConnected) {
      setSyncMessage("离线模式无法下载远端附件");
      return;
    }
    void downloadResource(activeNote.kb_id, activeNote.note_id, decodeURIComponent(name))
      .then((bytes) => {
        const blob = new Blob([new Uint8Array(bytes)]);
        const url = URL.createObjectURL(blob);
        const a = document.createElement("a");
        a.href = url;
        a.download = decodeURIComponent(name);
        a.click();
        window.setTimeout(() => URL.revokeObjectURL(url), 1000);
      })
      .catch((err) => setSyncMessage(`下载附件失败：${String(err)}`));
  };

  const handleInsertSnippet = (before: string, after = "", placeholder = "") => {
    if (!activeNote || isReadOnly) return;
    if (editorRef.current) {
      editorRef.current.insertSnippet(before, after, placeholder);
    } else {
      handleBodyChange(`${activeNote.body}${before}${placeholder}${after}`);
    }
  };

  const handleEditorScrollRatio = (ratio: number) => {
    const el = previewRef.current;
    if (!el || viewMode !== "split") return;
    const max = el.scrollHeight - el.clientHeight;
    if (max <= 0) return;
    ignorePreviewScrollRef.current = true;
    el.scrollTop = ratio * max;
    window.requestAnimationFrame(() => {
      ignorePreviewScrollRef.current = false;
    });
  };

  const handlePreviewScroll = () => {
    if (ignorePreviewScrollRef.current || viewMode !== "split") return;
    const el = previewRef.current;
    if (!el || !editorRef.current) return;
    const max = el.scrollHeight - el.clientHeight;
    if (max > 0) {
      editorRef.current.scrollToRatio(el.scrollTop / max);
    }
  };

  const handleImportMarkdownFile = (file: File) => {
    if (activeKb.is_read_only) return;
    void file.text().then((text) => {
      const title = file.name.endsWith(".md") ? file.name : `${file.name.replace(/\.[^.]+$/, "")}.md`;
      const targetFolder = filter.kind === "folder" && filter.path ? filter.path : "/";
      const tempId = `local-${Date.now()}`;
      const newNote: NoteItem = {
        kb_id: activeKbId,
        note_id: tempId,
        folder_path: targetFolder,
        title,
        format: "md",
        body: text,
        updated_at: new Date().toISOString().slice(0, 16).replace("T", " "),
        last_opened_at: new Date().toISOString().slice(0, 16).replace("T", " "),
        dirty: true,
        tag_ids: [],
      };
      setNotes((prev) => [newNote, ...prev]);
      setActiveNoteId(tempId);
      setShowWelcome(false);
      if (isConnected) {
        void saveNote({
          kb_id: activeKbId,
          folder_path: targetFolder,
          title,
          body: text,
          tag_ids: [],
        }).then((saved) => {
          if (saved) {
            setNotes((prev) => prev.map((n) => (n.note_id === tempId ? saved : n)));
            setActiveNoteId(saved.note_id);
          }
          setSyncMessage(`已导入：${title}`);
        });
      } else {
        setSyncMessage(`已导入（离线）：${title}`);
      }
    });
  };

  const handleExportMarkdown = () => {
    if (!activeNote) return;
    const filename = activeNote.title.endsWith(".md") ? activeNote.title : `${activeNote.title}.md`;
    const blob = new Blob([activeNote.body], { type: "text/markdown;charset=utf-8" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = filename;
    a.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  };

  const handleExportHtml = () => {
    if (!activeNote) return;
    const safeTitle = activeNote.title
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
    const htmlDoc = `<!DOCTYPE html><html><head><meta charset="utf-8"><title>${safeTitle}</title><style>body{max-width:820px;margin:32px auto;padding:0 20px;font-family:system-ui,-apple-system,sans-serif;line-height:1.7;color:#1f2937;}pre{background:#f3f4f6;padding:12px;border-radius:8px;overflow:auto;}code{font-family:ui-monospace,Consolas,monospace;}table{border-collapse:collapse;width:100%;}th,td{border:1px solid #d1d5db;padding:6px 10px;}img{max-width:100%;}</style></head><body>${renderedPreviewHtml}</body></html>`;
    const blob = new Blob([htmlDoc], { type: "text/html;charset=utf-8" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `${activeNote.title.replace(/\.md$/i, "")}.html`;
    a.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  };

  const handlePurgeTrashedNote = (note: NoteItem) => {
    if (!window.confirm(`确定彻底清除「${note.title}」吗？此操作将从本地数据库永久移除。`)) return;
    setNotes((prev) => prev.filter((n) => !(n.kb_id === note.kb_id && n.note_id === note.note_id)));
    setOpenTabs((prev) => prev.filter((t) => !(t.kb_id === note.kb_id && t.note_id === note.note_id)));
    if (activeNote && activeNote.kb_id === note.kb_id && activeNote.note_id === note.note_id) {
      setActiveNoteId("");
    }
    if (isConnected) {
      void purgeNoteRemote(note.kb_id, note.note_id).catch((err) =>
        setSyncMessage(`彻底移除失败：${String(err)}`)
      );
    }
    setSyncMessage(`已彻底移除：${note.title}`);
  };

  const handleEmptyTrash = () => {
    if (kbNotesTrash.length === 0) return;
    if (!window.confirm(`确定清空回收站（共 ${kbNotesTrash.length} 篇）吗？此操作将从本地数据库永久移除。`)) return;
    const targets = kbNotesTrash.slice();
    const ids = new Set(targets.map((n) => `${n.kb_id}:${n.note_id}`));
    setNotes((prev) => prev.filter((n) => !ids.has(`${n.kb_id}:${n.note_id}`)));
    setOpenTabs((prev) => prev.filter((t) => !ids.has(`${t.kb_id}:${t.note_id}`)));
    if (activeNote && ids.has(`${activeNote.kb_id}:${activeNote.note_id}`)) {
      setActiveNoteId("");
    }
    if (isConnected) {
      void Promise.allSettled(targets.map((n) => purgeNoteRemote(n.kb_id, n.note_id))).catch(() => {});
    }
    setSyncMessage("回收站已清空");
  };

  const handlePreviewClick = (e: React.MouseEvent<HTMLDivElement>) => {
    const target = e.target as HTMLElement;
    // 1. Interactive task checkbox toggle write-back
    if (target.tagName === "INPUT" && target.getAttribute("type") === "checkbox") {
      const idxAttr = target.getAttribute("data-task-index");
      if (idxAttr !== null && activeNote && !isReadOnly && activeNote.format === "md") {
        const idx = Number(idxAttr);
        if (Number.isFinite(idx)) {
          handleBodyChange(toggleTaskCheckboxAtIndex(activeNote.body, idx));
        }
      }
      return;
    }
    // 2. Internal wikilink / wiz:// jump
    const anchorEl = target.closest("a");
    if (!anchorEl) return;
    const wikiAttr = anchorEl.getAttribute("data-wikilink");
    const href = anchorEl.getAttribute("href") || "";
    let matchNote: NoteItem | undefined;
    if (wikiAttr) {
      e.preventDefault();
      const titleKey = decodeURIComponent(wikiAttr).toLowerCase().replace(/\.md$/i, "");
      matchNote = notes.find(
        (n) => !n.is_deleted && n.title.toLowerCase().replace(/\.md$/i, "") === titleKey
      );
    } else if (href.toLowerCase().startsWith("wiz://open_document")) {
      e.preventDefault();
      const m = /[?&]guid=([^&]+)/i.exec(href);
      if (m) {
        const guid = decodeURIComponent(m[1]);
        matchNote = notes.find((n) => n.note_id === guid);
      }
    }
    if (matchNote) {
      void handleOpenNote(matchNote.kb_id, matchNote.note_id);
      setShowWelcome(false);
    } else if (wikiAttr || href.toLowerCase().startsWith("wiz://")) {
      setSyncMessage(`未找到目标笔记：${wikiAttr ? decodeURIComponent(wikiAttr) : href}`);
    }
  };

  const handleCloseTab = (kbId: string, noteId: string) => {
    const nextTabs = openTabs.filter((t) => !(t.kb_id === kbId && t.note_id === noteId));
    setOpenTabs(nextTabs);
    if (activeNote && activeNote.kb_id === kbId && activeNote.note_id === noteId) {
      const fallback = nextTabs[nextTabs.length - 1];
      if (fallback) {
        void handleOpenNote(fallback.kb_id, fallback.note_id);
      } else {
        setActiveNoteId("");
        setShowWelcome(true);
      }
    }
  };

  const handleExportKbZip = async () => {
    const activeList = notes.filter((n) => n.kb_id === activeKbId && !n.is_deleted);
    if (activeList.length === 0) {
      setSyncMessage("当前知识库没有可导出的笔记");
      return;
    }
    const hydrated = activeList.slice();
    if (isConnected) {
      const missingIndices = hydrated
        .map((n, idx) => (!n.body ? idx : -1))
        .filter((idx) => idx >= 0);
      if (missingIndices.length > 0) {
        setSyncMessage(`正在拉取 ${missingIndices.length} 篇未缓存正文以准备导出…`);
        const fetchedUpdates = new Map<string, NoteItem>();
        const batchSize = 5;
        for (let i = 0; i < missingIndices.length; i += batchSize) {
          const chunk = missingIndices.slice(i, i + batchSize);
          await Promise.all(
            chunk.map(async (idx) => {
              const item = hydrated[idx];
              try {
                const full = await fetchNote(item.kb_id, item.note_id);
                if (full) {
                  hydrated[idx] = full;
                  fetchedUpdates.set(`${full.kb_id}:${full.note_id}`, full);
                }
              } catch {
                // keep existing content if offline/unreachable
              }
            })
          );
        }
        if (fetchedUpdates.size > 0) {
          setNotes((prev) =>
            prev.map((n) => fetchedUpdates.get(`${n.kb_id}:${n.note_id}`) ?? n)
          );
        }
      }
    }
    const usedPaths = new Set<string>();
    const entries = hydrated.map((n) => {
      const cleanFolder = (n.folder_path || "/").replace(/^\/+|\/+$/g, "");
      const safeTitle = (n.title || n.note_id).replace(/[\\/:*?"<>|]/g, "_").trim() || n.note_id;
      const lowerTitle = safeTitle.toLowerCase();
      let base = safeTitle;
      let ext = "";
      if (n.format === "md") {
        if (lowerTitle.endsWith(".md")) {
          base = safeTitle.slice(0, -3);
          ext = ".md";
        } else {
          ext = ".md";
        }
      } else if (lowerTitle.endsWith(".html")) {
        base = safeTitle.slice(0, -5);
        ext = ".html";
      } else if (lowerTitle.endsWith(".htm")) {
        base = safeTitle.slice(0, -4);
        ext = ".htm";
      } else {
        ext = ".html";
      }
      const joinPath = (name: string) => (cleanFolder ? `${cleanFolder}/${name}` : name);
      let path = joinPath(`${base}${ext}`);
      if (usedPaths.has(path)) {
        const suffix = n.note_id.slice(0, 6) || "dup";
        path = joinPath(`${base}-${suffix}${ext}`);
        let seq = 2;
        while (usedPaths.has(path)) {
          path = joinPath(`${base}-${suffix}-${seq}${ext}`);
          seq += 1;
        }
      }
      usedPaths.add(path);
      const content = n.format === "md" ? extractWizMarkdownIfHtml(n.body) : n.body;
      return { path, content };
    });
    const manifest = {
      kbId: activeKbId,
      kbName: activeKb.name,
      exportedAt: new Date().toISOString(),
      noteCount: entries.length,
      files: entries.map((e) => e.path),
    };
    entries.push({ path: "_manifest.json", content: JSON.stringify(manifest, null, 2) });
    const zipBlob = buildUtf8Zip(entries);
    const url = URL.createObjectURL(zipBlob);
    const a = document.createElement("a");
    a.href = url;
    const dateStr = new Date().toISOString().slice(0, 10);
    const safeKb = activeKb.name.replace(/[\\/:*?"<>|]/g, "_");
    a.download = `wiznote-export-${safeKb}-${dateStr}.zip`;
    a.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    setSyncMessage(`已导出全库 ${hydrated.length} 篇笔记`);
  };

  const handleCreateFolder = (parentPath: string, name: string) => {
    if (activeKb.is_read_only) return;
    const path = parentPath === "/" ? `/${name}` : `${parentPath}/${name}`;
    if (folders.some((f) => f.kb_id === activeKbId && f.path === path)) return;
    setFolders((prev) => [
      ...prev,
      { kb_id: activeKbId, path, name, parent_path: parentPath },
    ]);
    setFilter({ kind: "folder", path });
    setShowWelcome(false);
    if (isConnected) {
      void createFolderRemote(activeKbId, path)
        .then(() => listPendingOps())
        .then((ops) => setPendingOpsCount(ops.length))
        .catch((err) => setSyncMessage(`创建目录失败：${String(err)}`));
    }
  };

  const handleCreateNote = (targetKbId?: string) => {
    const kbId = targetKbId ?? activeKbId;
    const kb = kbs.find((k) => k.kb_id === kbId);
    if (!kb || kb.is_read_only) return;
    const folder =
      !targetKbId && filter.kind === "folder" && filter.path ? filter.path : "/";
    const tagIds = !targetKbId && filter.kind === "tag" ? [filter.tagId] : [];
    const id = `note-${Date.now()}`;
    const ts = nowStamp();
    const newNote: NoteItem = {
      kb_id: kbId,
      note_id: id,
      folder_path: folder,
      title: "新建笔记",
      format: "md",
      updated_at: ts,
      last_opened_at: ts,
      tag_ids: tagIds,
      dirty: true,
      body: "# 新建笔记\n\n",
    };
    setNotes((prev) => [newNote, ...prev]);
    setActiveKbId(kbId);
    if (targetKbId || filter.kind === "trash") {
      setFilter({ kind: "folder", path: "" });
    }
    setActiveNoteId(id);
    setShowWelcome(false);
    if (isConnected) {
      void saveNote({
        kb_id: kbId,
        note_id: id,
        folder_path: folder,
        title: newNote.title,
        body: newNote.body,
        tag_ids: tagIds,
      })
        .then(() => listPendingOps())
        .then((ops) => setPendingOpsCount(ops.length))
        .catch((err) => setSyncMessage(`新建保存失败：${String(err)}`));
    }
  };

  const handleMoveToTrash = () => {
    if (!activeNote || activeKb.is_read_only || activeNote.is_deleted) return;
    setNotes((prev) =>
      prev.map((n) =>
        n.note_id === activeNote.note_id && n.kb_id === activeNote.kb_id
          ? { ...n, is_deleted: true, dirty: true, updated_at: nowStamp() }
          : n
      )
    );
    if (isConnected) {
      void deleteNoteRemote(activeNote.kb_id, activeNote.note_id)
        .then(() => listPendingOps())
        .then((ops) => setPendingOpsCount(ops.length))
        .catch((err) => setSyncMessage(`删除失败：${String(err)}`));
    }
  };

  const handleRestoreNote = () => {
    if (!activeNote || activeKb.is_read_only || !activeNote.is_deleted) return;
    setNotes((prev) =>
      prev.map((n) =>
        n.note_id === activeNote.note_id && n.kb_id === activeNote.kb_id
          ? { ...n, is_deleted: false, dirty: true, updated_at: nowStamp() }
          : n
      )
    );
    if (isConnected) {
      void restoreNoteRemote(activeNote.kb_id, activeNote.note_id)
        .then(() => listPendingOps())
        .then((ops) => setPendingOpsCount(ops.length))
        .catch((err) => setSyncMessage(`恢复失败：${String(err)}`));
    }
  };

  const handleBodyChange = (next: string) => {
    if (!activeNote || isReadOnly) return;
    const targetKbId = activeNote.kb_id;
    const targetNoteId = activeNote.note_id;
    const fallbackMeta = {
      folder_path: activeNote.folder_path,
      title: activeNote.title,
      tag_ids: activeNote.tag_ids,
    };
    setNotes((prev) =>
      prev.map((n) =>
        n.note_id === targetNoteId && n.kb_id === targetKbId
          ? { ...n, body: next, dirty: true, updated_at: nowStamp() }
          : n
      )
    );
    if (isConnected) {
      const key = `${targetKbId}::${targetNoteId}`;
      const existingTimer = saveTimersRef.current.get(key);
      if (existingTimer) {
        window.clearTimeout(existingTimer.timer);
      }
      const flush = async () => {
        saveTimersRef.current.delete(key);
        const latest = notesRef.current.find(
          (n) => n.kb_id === targetKbId && n.note_id === targetNoteId
        );
        try {
          await saveNote({
            kb_id: targetKbId,
            note_id: targetNoteId,
            folder_path: latest?.folder_path ?? fallbackMeta.folder_path,
            title: latest?.title ?? fallbackMeta.title,
            tag_ids: latest?.tag_ids ?? fallbackMeta.tag_ids,
            body: latest?.body ?? next,
          });
          const ops = await listPendingOps();
          setPendingOpsCount(ops.length);
          setSyncMessage("已本地落盘，待同步队列已更新");
        } catch (err) {
          setSyncMessage(`本地保存失败：${String(err)}`);
        }
      };
      const timer = window.setTimeout(() => {
        void flush();
      }, 600);
      saveTimersRef.current.set(key, { timer, flush });
    }
  };

  const handleConvertLegacyCopy = async () => {
    if (!activeNote || activeNote.format !== "html_legacy") return;
    if (isConnected) {
      try {
        const copy = await convertLegacyCopyRemote(
          activeNote.kb_id,
          activeNote.note_id,
          personalKbId
        );
        if (copy) {
          setNotes((prev) => [copy, ...prev]);
          setActiveKbId(copy.kb_id);
          setFilter({ kind: "folder", path: copy.folder_path });
          setActiveNoteId(copy.note_id);
          setShowWelcome(false);
          const ops = await listPendingOps();
          setPendingOpsCount(ops.length);
          setSyncMessage("已另存为可编辑的 Markdown 副本");
          return;
        }
      } catch (err) {
        setSyncMessage(`转换副本失败：${String(err)}`);
        return;
      }
    }
    const textBody = sanitizeLegacyHtml(activeNote.body)
      .replace(/<h1[^>]*>(.*?)<\/h1>/gi, "# $1\n\n")
      .replace(/<p[^>]*>(.*?)<\/p>/gi, "$1\n\n")
      .replace(/<[^>]+>/g, "")
      .trim();
    const ts = nowStamp();
    const copy: NoteItem = {
      kb_id: personalKbId,
      note_id: `note-copy-${Date.now()}`,
      folder_path: activeNote.folder_path,
      title: `${activeNote.title}（Markdown 副本）`,
      format: "md",
      body: textBody,
      tag_ids: [...activeNote.tag_ids],
      updated_at: ts,
      last_opened_at: ts,
      dirty: true,
    };
    setNotes((prev) => [copy, ...prev]);
    setActiveKbId(personalKbId);
    setFilter({ kind: "folder", path: copy.folder_path });
    setActiveNoteId(copy.note_id);
    setShowWelcome(false);
  };

  return (
    <div className="app-shell">
      <aside className="sidebar">
        <div className="brand" style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 6 }}>
          <span>WizNote Next</span>
          <button
            type="button"
            title="点击查看版本与构建信息"
            onClick={() => setShowVersionModal(true)}
            style={{
              fontSize: 11,
              fontWeight: 500,
              color: "#6b7280",
              background: "#f3f4f6",
              border: "1px solid #e5e7eb",
              borderRadius: 999,
              padding: "1px 7px",
              cursor: "pointer",
            }}
          >
            v{appVersion?.version ?? "0.1.0"}
          </button>
        </div>

        <button
          type="button"
          className={`nav-item home-entry ${showWelcome ? "active" : ""}`}
          onClick={() => setShowWelcome(true)}
        >
          <span>首页 · 最近与未读</span>
        </button>

        <div className="sidebar-divider" />

        <div className="section-header-row">
          <span className="section-label">知识库</span>
          <button
            type="button"
            className="btn-account"
            style={{ padding: "1px 6px", fontSize: 11 }}
            title="导出当前知识库为 Markdown 目录 ZIP"
            onClick={handleExportKbZip}
          >
            全库导出
          </button>
        </div>
        {kbs.map((kb) => (
          <button
            key={kb.kb_id}
            className={`nav-item ${!showWelcome && kb.kb_id === activeKbId ? "active" : ""}`}
            onClick={() => {
              setActiveKbId(kb.kb_id);
              setFilter({ kind: "folder", path: "" });
              setShowWelcome(false);
              const first = notes.find((n) => n.kb_id === kb.kb_id && !n.is_deleted);
              if (first) setActiveNoteId(first.note_id);
              if (isConnected) {
                void refreshKbFromCore(kb.kb_id).then((loaded) => {
                  if (loaded.length === 0) {
                    void handleSyncActiveKb(kb.kb_id);
                  }
                });
              }
            }}
          >
            <span className="nav-item-text">{kb.name}</span>
            {kb.is_read_only && <span className="badge-ro">只读</span>}
          </button>
        ))}

        <div className="sidebar-divider" />

        <div className="sidebar-scroll">
          <FolderTree
            folders={kbFolders}
            notes={kbNotesActive}
            activeFolderPath={!showWelcome && filter.kind === "folder" ? filter.path : "__none__"}
            onSelectFolder={(path) => {
              setFilter({ kind: "folder", path });
              setShowWelcome(false);
              setSearchQuery("");
            }}
            canCreateFolder={!activeKb.is_read_only}
            onCreateFolder={handleCreateFolder}
            onRenameFolder={handleRenameFolder}
            onDeleteFolder={handleDeleteFolder}
          />

          <div className="sidebar-divider" />

          <div className="section-header-row">
            <span className="section-label">标签</span>
            {!activeKb.is_read_only && (
              <button
                type="button"
                className="icon-btn"
                title="新建标签"
                onClick={handleCreateTag}
              >
                +
              </button>
            )}
          </div>
          <div className="tag-list">
            {kbTags.length === 0 && (
              <div className="sidebar-empty-hint">暂无标签</div>
            )}
            {kbTags.map((tag) => {
              const count = kbNotesActive.filter((n) =>
                n.tag_ids.includes(tag.tag_id)
              ).length;
              const isActive = !showWelcome && filter.kind === "tag" && filter.tagId === tag.tag_id;
              return (
                <button
                  key={tag.tag_id}
                  type="button"
                  className={`tree-row tag-row ${isActive ? "active" : ""}`}
                  onClick={() => {
                    setFilter({ kind: "tag", tagId: tag.tag_id });
                    setShowWelcome(false);
                    setSearchQuery("");
                  }}
                >
                  <span className="tree-chevron">#</span>
                  <span className="tree-label">{tag.name}</span>
                  {!activeKb.is_read_only && (
                    <span
                      className="tree-hover-actions"
                      onClick={(e) => {
                        e.stopPropagation();
                        handleDeleteTag(tag.tag_id, tag.name);
                      }}
                    >
                      <span className="tree-mini-btn danger" title="删除标签">×</span>
                    </span>
                  )}
                  <span className="tree-count">{count}</span>
                </button>
              );
            })}
          </div>

          <div className="sidebar-divider" />

          <button
            type="button"
            className={`tree-row tag-row ${!showWelcome && filter.kind === "trash" ? "active" : ""}`}
            onClick={() => {
              setFilter({ kind: "trash" });
              setShowWelcome(false);
              setSearchQuery("");
            }}
          >
            <span className="tree-chevron">🗑</span>
            <span className="tree-label">回收站</span>
            <span className="tree-count">{kbNotesTrash.length}</span>
          </button>
        </div>

        <div className="account-bar">
          <div className="account-info">
            <div className="account-user" title={session.userId}>{session.userId}</div>
            <div className="account-server" title={session.serverUrl}>{session.serverUrl}</div>
          </div>
          <div className="account-actions">
            <button
              type="button"
              className="btn-account"
              onClick={() => {
                refreshSavedAccounts();
                if (session.isOfflineDemo) setShowLogin(true);
                else setShowAccounts(true);
              }}
            >
              {session.isOfflineDemo ? "登录" : "切换"}
            </button>
            {!session.isOfflineDemo && (
              <button
                type="button"
                className="btn-account"
                onClick={() => {
                  void handleLogout();
                }}
              >
                退出
              </button>
            )}
          </div>
        </div>
      </aside>

      <section className="note-list-pane">
        <div className="list-toolbar">
          <div className="search-box">
            <input
              type="text"
              ref={searchInputRef}
              placeholder="搜索标题 / 正文 / 目录…"
              value={searchQuery}
              onChange={(e) => setSearchQuery(e.target.value)}
            />
            {searchQuery && (
              <button
                type="button"
                className="search-clear-btn"
                title="清除搜索"
                onClick={() => setSearchQuery("")}
              >
                ×
              </button>
            )}
          </div>
          {!activeKb.is_read_only && (
            <button
              type="button"
              className="btn-new-note"
              title="新建笔记"
              onClick={() => handleCreateNote()}
            >
              + 笔记
            </button>
          )}
          {!activeKb.is_read_only && filter.kind !== "trash" && (
            <>
              <button
                type="button"
                className="btn-account"
                title="导入本地 Markdown"
                onClick={() => importInputRef.current?.click()}
              >
                导入
              </button>
              <input
                ref={importInputRef}
                type="file"
                accept=".md,.markdown,.txt"
                style={{ display: "none" }}
                onChange={(e) => {
                  const f = e.target.files?.[0];
                  if (f) handleImportMarkdownFile(f);
                  e.target.value = "";
                }}
              />
            </>
          )}
          {filter.kind === "trash" && kbNotesTrash.length > 0 && (
            <button
              type="button"
              className="btn-toolbar-danger"
              onClick={handleEmptyTrash}
            >
              清空
            </button>
          )}
        </div>
        <div className="active-folder-hint">
          {activeKb.name} / {activeFilterLabel}
          {pendingOpsCount > 0 && (
            <button
              type="button"
              style={{
                marginLeft: 6,
                background: "none",
                border: "none",
                color: "#2563eb",
                cursor: "pointer",
                padding: 0,
                fontSize: "inherit",
              }}
              onClick={() => {
                void listPendingOps().then((ops) => {
                  setPendingOpsList(ops);
                  setPendingOpsCount(ops.length);
                  setShowPendingOps(true);
                });
              }}
            >
              · 待同步 {pendingOpsCount}
            </button>
          )}
          {syncMessage && ` · ${syncMessage}`}
          <select
            className="sort-select"
            aria-label="排序方式"
            value={sortBy}
            onChange={(e) => setSortBy(e.target.value as "updated" | "title")}
          >
            <option value="updated">按时间</option>
            <option value="title">按标题</option>
          </select>
        </div>
        <div className="note-list">
          {visibleNotes.map((note) => (
            <button
              key={note.note_id}
              className={`note-card ${!showWelcome && activeNote?.note_id === note.note_id ? "active" : ""}`}
              onClick={() => {
                void handleOpenNote(note.kb_id, note.note_id);
              }}
            >
              <div className="note-title">
                {(note.is_pinned || pinnedKeys.has(`${note.kb_id}:${note.note_id}`)) && (
                  <span className="badge-pin" title="已置顶">置顶</span>
                )}
                {note.title}
                {!note.last_opened_at && !note.is_deleted && (
                  <span className="badge-unread">未读</span>
                )}
                {note.dirty && !note.is_deleted && (
                  <span className="badge-unread">待同步</span>
                )}
                {note.conflict_of && (
                  <span className="badge-ro">冲突副本</span>
                )}
                {note.format === "html_legacy" && <span className="badge-legacy">HTML</span>}
              </div>
              {note.tag_ids.length > 0 && (
                <div className="note-tags-row">
                  {note.tag_ids.map((tid) => {
                    const t = kbTags.find((x) => x.tag_id === tid);
                    return (
                      <span key={tid} className="tag-chip">
                        #{t?.name ?? tid}
                      </span>
                    );
                  })}
                </div>
              )}
              <div className="note-meta">
                <span>{note.folder_path}</span>
                <span>{note.updated_at}</span>
              </div>
            </button>
          ))}
          {visibleNotes.length === 0 && (
            <div className="empty-state">
              {searchQuery.trim() ? (
                <>
                  <div>当前搜索「{searchQuery.trim()}」在此视图下无匹配</div>
                  <button
                    type="button"
                    className="btn-inline-link"
                    onClick={() => setSearchQuery("")}
                  >
                    清除搜索
                  </button>
                </>
              ) : (
                "当前视图没有匹配的笔记"
              )}
            </div>
          )}
        </div>
      </section>

      <main className="editor-pane">
        {showWelcome ? (
          <WelcomeView
            kbs={kbs}
            notes={notes}
            onOpenNote={handleOpenNote}
            onCreatePersonalNote={() => handleCreateNote(personalKbId)}
          />
        ) : (
          <>
            {openTabs.length > 0 && (
              <div className="tab-bar" role="tablist" aria-label="已打开笔记标签页">
                {openTabs.map((t) => {
                  const isActive = activeNote?.kb_id === t.kb_id && activeNote?.note_id === t.note_id;
                  return (
                    <div
                      key={`${t.kb_id}:${t.note_id}`}
                      role="tab"
                      aria-selected={isActive}
                      className={`doc-tab ${isActive ? "active" : ""}`}
                      onClick={() => {
                        setActiveKbId(t.kb_id);
                        void handleOpenNote(t.kb_id, t.note_id);
                        setShowWelcome(false);
                      }}
                    >
                      <span className="doc-tab-title" title={t.title}>{t.title}</span>
                      <button
                        type="button"
                        className="doc-tab-close"
                        title="关闭标签页"
                        onClick={(e) => {
                          e.stopPropagation();
                          handleCloseTab(t.kb_id, t.note_id);
                        }}
                      >
                        ×
                      </button>
                    </div>
                  );
                })}
              </div>
            )}
            <header className="toolbar">
              <div className="toolbar-title">
                {activeNote && !isReadOnly ? (
                  <input
                    className="toolbar-title-input"
                    type="text"
                    value={titleDraft}
                    onChange={(e) => setTitleDraft(e.target.value)}
                    onBlur={() => handleRenameNoteTitle(titleDraft)}
                    onKeyDown={(e) => {
                      if (e.key === "Enter") {
                        e.currentTarget.blur();
                      }
                    }}
                  />
                ) : (
                  activeNote?.title ?? "未选择笔记"
                )}
                {activeKb.is_read_only && <span className="badge-ro">群组只读</span>}
              </div>
              <div className="toolbar-actions">
                {activeNote && (
                  <button
                    type="button"
                    className={`btn-account ${activeNote && (activeNote.is_pinned || pinnedKeys.has(`${activeNote.kb_id}:${activeNote.note_id}`)) ? "active" : ""}`}
                    title={activeNote && (activeNote.is_pinned || pinnedKeys.has(`${activeNote.kb_id}:${activeNote.note_id}`)) ? "取消置顶" : "置顶笔记"}
                    onClick={handleTogglePin}
                  >
                    {activeNote && (activeNote.is_pinned || pinnedKeys.has(`${activeNote.kb_id}:${activeNote.note_id}`)) ? "已置顶" : "置顶"}
                  </button>
                )}
                {isConnected && (
                  <button
                    type="button"
                    className="btn-account"
                    disabled={isSyncing}
                    onClick={() => {
                      void handleSyncActiveKb();
                    }}
                  >
                    {isSyncing ? "同步中…" : pendingOpsCount > 0 ? `同步 (${pendingOpsCount})` : "同步"}
                  </button>
                )}
                {activeNote && !activeKb.is_read_only && !activeNote.is_deleted && (
                  <button
                    type="button"
                    className="btn-toolbar-danger"
                    onClick={handleMoveToTrash}
                  >
                    删除
                  </button>
                )}
                {activeNote && activeNote.format === "md" && (
                  <>
                    <button
                      type="button"
                      className={`btn-account ${showToc && sideTab === "toc" ? "active" : ""}`}
                      onClick={() => {
                        if (showToc && sideTab === "toc") setShowToc(false);
                        else { setSideTab("toc"); setShowToc(true); }
                      }}
                    >
                      大纲
                    </button>
                    <button
                      type="button"
                      className={`btn-account ${showToc && sideTab === "backlinks" ? "active" : ""}`}
                      onClick={() => {
                        if (showToc && sideTab === "backlinks") setShowToc(false);
                        else { setSideTab("backlinks"); setShowToc(true); }
                      }}
                    >
                      双链 ({backlinks.length})
                    </button>
                  </>
                )}
                {activeNote && isConnected && (
                  <button
                    type="button"
                    className="btn-account"
                    onClick={() => {
                      setShowRevisions(true);
                      setRevisionsLoading(true);
                      setSelectedRevId(null);
                      setRevPreviewBody("");
                      void listRevisions(activeNote.kb_id, activeNote.note_id)
                        .then((list) => setRevisions(list))
                        .catch((err) => setSyncMessage(`加载历史失败：${String(err)}`))
                        .finally(() => setRevisionsLoading(false));
                    }}
                  >
                    历史
                  </button>
                )}
                {activeNote && isConnected && !activeNote.is_deleted && (
                  <button
                    type="button"
                    className="btn-account"
                    onClick={() => {
                      setShareResult(null);
                      setShareError(null);
                      setSharePassword("");
                      setShareExpireDays("");
                      setShowShareModal(true);
                    }}
                  >
                    共享外链
                  </button>
                )}
                <label className="breaks-toggle" title="关闭为严格 CommonMark；开启为单换行直接 <br>">
                  <input
                    type="checkbox"
                    checked={breaks}
                    onChange={(e) => setBreaks(e.target.checked)}
                  />
                  单换行换行（breaks）
                </label>
                {activeNote && activeNote.is_deleted && (
                  <button
                    type="button"
                    className="btn-toolbar-danger"
                    onClick={() => handlePurgeTrashedNote(activeNote)}
                  >
                    彻底删除
                  </button>
                )}
                {activeNote && (
                  <>
                    <button type="button" className="btn-account" title="导出 Markdown" onClick={handleExportMarkdown}>
                      .md
                    </button>
                    <button type="button" className="btn-account" title="导出 HTML" onClick={handleExportHtml}>
                      .html
                    </button>
                    <button type="button" className="btn-account" title="打印或另存为 PDF" onClick={() => window.print()}>
                      打印
                    </button>
                  </>
                )}
                <button
                  type="button"
                  className="btn-account"
                  title="缩小正文字号"
                  onClick={() => setPreviewFontSize((s) => Math.max(12, s - 1))}
                >
                  A-
                </button>
                <button
                  type="button"
                  className="btn-account"
                  title="放大正文字号"
                  onClick={() => setPreviewFontSize((s) => Math.min(22, s + 1))}
                >
                  A+
                </button>
                <button
                  type="button"
                  className="btn-account"
                  title={darkMode ? "切换亮色主题" : "切换深色主题"}
                  onClick={() => setDarkMode((v) => !v)}
                >
                  {darkMode ? "☀" : "☾"}
                </button>
                <div className="mode-group">
                  <button
                    className={viewMode === "edit" ? "active" : ""}
                    onClick={() => setViewMode("edit")}
                  >
                    编辑
                  </button>
                  <button
                    className={viewMode === "split" ? "active" : ""}
                    onClick={() => setViewMode("split")}
                  >
                    分屏
                  </button>
                  <button
                    className={viewMode === "preview" ? "active" : ""}
                    onClick={() => setViewMode("preview")}
                  >
                    预览
                  </button>
                </div>
              </div>
            </header>

            {activeNote?.is_deleted && (
              <div className="trash-banner">
                <span>该笔记位于回收站中，当前为只读预览。</span>
                {!activeKb.is_read_only && (
                  <button onClick={handleRestoreNote}>恢复到原目录</button>
                )}
              </div>
            )}

            {activeNote?.conflict_of && !activeNote.is_deleted && (
              <div className="legacy-banner">
                <span>这是冲突副本，原文已保留服务器版本。</span>
                {!activeKb.is_read_only && isConnected && (
                  <>
                    <button type="button" onClick={() => handleResolveConflict("keep_local")}>保留本地</button>
                    <button type="button" onClick={() => handleResolveConflict("keep_remote")}>采用远端</button>
                    <button type="button" onClick={() => handleResolveConflict("keep_both")}>两个都留</button>
                  </>
                )}
              </div>
            )}

            {activeNote?.format === "html_legacy" && !activeNote.is_deleted && (
              <div className="legacy-banner">
                <span>历史 HTML 笔记默认只读，避免静默转换丢失原有排版。</span>
                <button onClick={handleConvertLegacyCopy}>另存为 Markdown 副本</button>
                  <button
                    type="button"
                    className="btn-account"
                    style={{ marginLeft: 6 }}
                    onClick={() => setShowLegacySource((v) => !v)}
                  >
                    {showLegacySource ? "返回预览" : "查看源码"}
                  </button>
              </div>
            )}

            {activeNote && !isReadOnly && (
              <div className="note-meta-bar">
                <label className="meta-folder-picker">
                  <span>目录</span>
                  <select
                    value={activeNote.folder_path}
                    onChange={(e) => handleMoveNoteFolder(e.target.value)}
                  >
                    {!kbFolders.some((f) => f.path === activeNote.folder_path) && (
                      <option value={activeNote.folder_path}>{activeNote.folder_path}</option>
                    )}
                    {kbFolders.map((f) => (
                      <option key={f.path} value={f.path}>
                        {f.path}
                      </option>
                    ))}
                  </select>
                </label>
                <div className="meta-tags-picker">
                  {activeNote.tag_ids.map((tid) => {
                    const t = kbTags.find((x) => x.tag_id === tid);
                    return (
                      <span key={tid} className="tag-chip editable">
                        #{t?.name ?? tid}
                        <button
                          type="button"
                          className="tag-remove-btn"
                          onClick={() => handleRemoveTagFromNote(tid)}
                        >
                          ×
                        </button>
                      </span>
                    );
                  })}
                  {kbTags.some((t) => !activeNote.tag_ids.includes(t.tag_id)) && (
                    <select
                      className="tag-add-select"
                      value=""
                      onChange={(e) => handleAddTagToNote(e.target.value)}
                    >
                      <option value="">+ 标签</option>
                      {kbTags
                        .filter((t) => !activeNote.tag_ids.includes(t.tag_id))
                        .map((t) => (
                          <option key={t.tag_id} value={t.tag_id}>
                            #{t.name}
                          </option>
                        ))}
                    </select>
                  )}
                </div>
              </div>
            )}

            {authExpired && (
              <div className="auth-expired-banner">
                <span>登录会话已过期（301），请重新登录以继续同步。</span>
                <button type="button" className="btn-account" onClick={() => { setAuthExpired(false); setShowLogin(true); }}>
                  重新登录
                </button>
              </div>
            )}
            {activeNote && !isReadOnly && activeNote.format === "md" && viewMode !== "preview" && (
              <MarkdownToolbar
                onInsertSnippet={handleInsertSnippet}
                onUploadImage={handleUploadImageFile}
                onUploadAttachment={handleUploadAttachmentFile}
              />
            )}
            {activeAttachments.length > 0 && (
              <div className="attachment-bar">
                <span className="attachment-label">附件</span>
                {activeAttachments.map((name) => (
                  <button
                    key={name}
                    type="button"
                    className="attachment-chip"
                    onClick={() => handleDownloadAttachment(name)}
                    title="点击下载附件"
                  >
                    📎 {decodeURIComponent(name)}
                  </button>
                ))}
              </div>
            )}
            <div className={`workspace mode-${activeNote?.format === "html_legacy" && !showLegacySource ? "preview" : viewMode}`} style={{ position: "relative", fontSize: `${previewFontSize}px` }}>
              {(activeNote?.format === "html_legacy" ? showLegacySource : viewMode !== "preview") && activeNote && (
                <div className="pane-editor">
                  <CodeMirrorEditor
                    ref={editorRef}
                    noteKey={`${activeNote.kb_id}:${activeNote.note_id}`}
                    value={activeNote.body}
                    readOnly={isReadOnly}
                    onChange={handleBodyChange}
                    onUploadImage={handleUploadImageFile}
                    onScrollRatio={handleEditorScrollRatio}
                  />
                </div>
              )}
              {activeNote && activeNote.format === "html_legacy" && !showLegacySource ? (
                <iframe
                  className="pane-preview legacy-iframe"
                  title={`旧版 HTML 预览：${activeNote.title}`}
                  sandbox=""
                  srcDoc={`<!DOCTYPE html><html><head><meta charset="utf-8"><style>body{font-family:system-ui,-apple-system,sans-serif;line-height:1.65;color:#1f2937;padding:20px 24px;margin:0;word-break:break-word;}img{max-width:100%;height:auto;}pre{overflow-x:auto;background:#f3f4f6;padding:12px;border-radius:6px;}</style></head><body>${renderedPreviewHtml}</body></html>`}
                  style={{ border: "none", width: "100%", height: "100%", background: "#fff" }}
                />
              ) : (
                viewMode !== "edit" && activeNote && (
                  <div
                    ref={previewRef}
                    className="pane-preview markdown-body"
                    style={{ fontSize: `${previewFontSize}px` }}
                    onScroll={handlePreviewScroll}
                    onClick={handlePreviewClick}
                    dangerouslySetInnerHTML={{ __html: renderedPreviewHtml }}
                  />
                )
              )}
              {showToc && activeNote && (
                <aside className="toc-panel">
                  <div className="side-stats-card">
                    <span>{noteStats.words} 词/字</span>
                    <span>·</span>
                    <span>{noteStats.chars} 字符</span>
                    <span>·</span>
                    <span>约 {noteStats.readMinutes} 分钟</span>
                  </div>
                  <div className="side-panel-tabs">
                    <button
                      type="button"
                      className={sideTab === "toc" ? "active" : ""}
                      onClick={() => setSideTab("toc")}
                    >
                      大纲 ({tocItems.length})
                    </button>
                    <button
                      type="button"
                      className={sideTab === "backlinks" ? "active" : ""}
                      onClick={() => setSideTab("backlinks")}
                    >
                      反链 ({backlinks.length})
                    </button>
                  </div>
                  {sideTab === "backlinks" ? (
                    <div className="backlink-list">
                      {backlinks.length === 0 ? (
                        <div className="sidebar-empty-hint">暂无其他笔记引用当前文档</div>
                      ) : (
                        backlinks.map((bl) => (
                          <button
                            key={`${bl.kb_id}:${bl.note_id}`}
                            type="button"
                            className="backlink-item"
                            onClick={() => {
                              setActiveKbId(bl.kb_id);
                              void handleOpenNote(bl.kb_id, bl.note_id);
                              setShowWelcome(false);
                            }}
                          >
                            <div className="backlink-title">{bl.title}</div>
                            <div className="backlink-path">{bl.folder_path}</div>
                          </button>
                        ))
                      )}
                    </div>
                  ) : (
                    <>
                    {tocItems.length === 0 && (
                      <div className="sidebar-empty-hint">当前笔记暂无标题大纲</div>
                    )}
                  {tocItems.map((item) => (
                    <div
                      key={item.id}
                      style={{
                        paddingLeft: (item.level - 1) * 12,
                        paddingTop: 4,
                        paddingBottom: 4,
                        cursor: "pointer",
                        color: "#4b5563",
                        whiteSpace: "nowrap",
                        overflow: "hidden",
                        textOverflow: "ellipsis",
                      }}
                      title={item.text}
                      onClick={() => {
                        document.getElementById(item.id)?.scrollIntoView({ behavior: "smooth", block: "start" });
                      }}
                    >
                      {item.text}
                    </div>
                  ))}
                    </>
                  )}
                </aside>
              )}
            </div>
          </>
        )}
      </main>

      {showVersionModal && (
        <div className="modal-backdrop" onClick={() => setShowVersionModal(false)}>
          <div className="modal-card" style={{ maxWidth: 420 }} onClick={(e) => e.stopPropagation()}>
            <div className="modal-header">
              <h3>关于 WizNote Next</h3>
              <button type="button" className="btn-account" onClick={() => setShowVersionModal(false)}>
                关闭
              </button>
            </div>
            <div style={{ fontSize: 13, lineHeight: 1.9, color: "#374151" }}>
              <div><strong>客户端版本：</strong>v{appVersion?.version ?? "0.1.0"}</div>
              <div><strong>Git Commit：</strong><code>{appVersion?.gitHash ?? "unknown"}</code></div>
              <div><strong>构建目标：</strong><code>{appVersion?.buildTarget ?? "unknown"}</code></div>
              <div><strong>运行环境：</strong>{isTauriEnv() ? "Tauri 2 桌面端" : "浏览器预览"}</div>
              <div><strong>当前账号：</strong>{session.userId}（{session.serverUrl}）</div>
              <div><strong>离线资源缓存：</strong>{resourceCacheStats.file_count} 个文件（{formatCacheBytes(resourceCacheStats.total_bytes)}）</div>
            </div>
            <div className="modal-actions" style={{ marginTop: 14, display: "flex", gap: 8, justifyContent: "flex-end" }}>
              {isTauriEnv() && (
                <button
                  type="button"
                  className="btn-account"
                  onClick={() => {
                    void clearResourceCache()
                      .then(() => {
                        Object.values(resolvedResUrls).forEach((u) => {
                          if (u.startsWith("blob:")) URL.revokeObjectURL(u);
                        });
                        setResourceCacheStats({ file_count: 0, total_bytes: 0 });
                        setResolvedResUrls({});
                        setSyncMessage("已清理离线图片/资源缓存");
                      })
                      .catch((err) => setSyncMessage(`清理缓存失败：${String(err)}`));
                  }}
                >
                  清理资源缓存
                </button>
              )}
              <button
                type="button"
                className="btn-primary"
                onClick={() => {
                  const info = `WizNote Next v${appVersion?.version ?? "0.1.0"} (${appVersion?.gitHash ?? "unknown"}, ${appVersion?.buildTarget ?? "unknown"})`;
                  void navigator.clipboard?.writeText(info);
                  setSyncMessage("已复制版本信息");
                  setShowVersionModal(false);
                }}
              >
                复制版本信息
              </button>
            </div>
          </div>
        </div>
      )}
      {showQuickOpen && (
        <div className="modal-backdrop" onClick={() => setShowQuickOpen(false)}>
          <div className="modal-card quick-open-card" onClick={(e) => e.stopPropagation()}>
            <div className="modal-header">
              <h3>快速跳转笔记（Ctrl+K）</h3>
              <button type="button" className="icon-btn" onClick={() => setShowQuickOpen(false)}>×</button>
            </div>
            <input
              type="text"
              className="quick-open-input"
              placeholder="输入标题或目录关键词…"
              value={quickOpenQuery}
              onChange={(e) => setQuickOpenQuery(e.target.value)}
              autoFocus
            />
            <div className="quick-open-list">
              {notes
                .filter((n) => !n.is_deleted)
                .filter((n) => {
                  const q = quickOpenQuery.trim().toLowerCase();
                  if (!q) return true;
                  return n.title.toLowerCase().includes(q) || n.folder_path.toLowerCase().includes(q);
                })
                .slice(0, 20)
                .map((n) => (
                  <button
                    key={`${n.kb_id}:${n.note_id}`}
                    type="button"
                    className="quick-open-item"
                    onClick={() => {
                      setActiveKbId(n.kb_id);
                      void handleOpenNote(n.kb_id, n.note_id);
                      setShowWelcome(false);
                      setShowQuickOpen(false);
                    }}
                  >
                    <span>{n.title}</span>
                    <span className="quick-open-path">{n.folder_path}</span>
                  </button>
                ))}
            </div>
          </div>
        </div>
      )}
      {showAccounts && (
        <div className="modal-backdrop" onClick={() => setShowAccounts(false)}>
          <div className="modal" onClick={(e) => e.stopPropagation()}>
            <div className="modal-title">切换账号</div>
            <div className="account-switch-list">
              {savedAccounts.map((account) => (
                <div key={account.account_id} className="account-switch-row">
                  <button
                    type="button"
                    className="btn-account"
                    onClick={() => {
                      void handleSwitchAccount(account.account_id).catch((err) =>
                        setSyncMessage(`切换失败：${String(err)}`)
                      );
                    }}
                  >
                    {account.user_id} · {account.server_url}
                    {account.account_id === session.accountId ? "（当前）" : ""}
                  </button>
                  <button
                    type="button"
                    className="btn-account"
                    onClick={() => {
                      void handleRemoveSavedAccount(account.account_id).catch((err) =>
                        setSyncMessage(`移除账号失败：${String(err)}`)
                      );
                    }}
                  >
                    移除
                  </button>
                </div>
              ))}
            </div>
            <div className="modal-actions">
              <button type="button" className="btn-account" onClick={() => { setShowAccounts(false); setShowLogin(true); }}>
                登录其他账号
              </button>
              <button type="button" className="btn-account" onClick={() => setShowAccounts(false)}>
                关闭
              </button>
            </div>
          </div>
        </div>
      )}
      {showLogin && (
        <LoginModal
          onLogin={handleLogin}
          onCancel={() => setShowLogin(false)}
          initialServerUrl={session.isOfflineDemo ? undefined : session.serverUrl}
          initialUserId={session.isOfflineDemo ? undefined : session.userId}
        />
      )}
      {showPendingOps && (
        <PendingOpsModal
          ops={pendingOpsList}
          onRetry={(opId) => {
            void retryPendingOp(opId)
              .then(() => listPendingOps())
              .then((ops) => {
                setPendingOpsList(ops);
                setPendingOpsCount(ops.length);
              });
          }}
          onDiscard={(opId) => {
            void discardPendingOp(opId)
              .then(() => listPendingOps())
              .then((ops) => {
                setPendingOpsList(ops);
                setPendingOpsCount(ops.length);
              });
          }}
          onFlushAll={() => {
            void flushPendingOps()
              .then(() => listPendingOps())
              .then((ops) => {
                setPendingOpsList(ops);
                setPendingOpsCount(ops.length);
                return refreshKbFromCore(activeKbId);
              })
              .catch((err) => setSyncMessage(`同步队列失败：${String(err)}`));
          }}
          onClose={() => setShowPendingOps(false)}
        />
      )}
      {showShareModal && activeNote && (
        <div className="modal-backdrop" onClick={() => setShowShareModal(false)}>
          <div className="modal-card" style={{ maxWidth: 460 }} onClick={(e) => e.stopPropagation()}>
            <h3 style={{ marginTop: 0 }}>共享外链 · {activeNote.title}</h3>
            <p style={{ fontSize: 12, opacity: 0.75, marginTop: 4 }}>
              通过当前 WizServer 为该笔记生成公开或加密外链（PC 与 Android 共享同一内核协议）。
            </p>
            <div style={{ display: "flex", gap: 8, marginTop: 12 }}>
              <input
                type="text"
                placeholder="访问密码（可选，留空无密码）"
                value={sharePassword}
                onChange={(e) => setSharePassword(e.target.value)}
                style={{ flex: 1, padding: "6px 8px" }}
              />
              <input
                type="number"
                min={0}
                placeholder="有效天数（空=永久）"
                value={shareExpireDays}
                onChange={(e) => setShareExpireDays(e.target.value)}
                style={{ width: 140, padding: "6px 8px" }}
              />
            </div>
            {shareError && (
              <div style={{ color: "#e05252", fontSize: 12, marginTop: 8 }}>{shareError}</div>
            )}
            {shareResult && (
              <div style={{ marginTop: 12, padding: 10, borderRadius: 6, background: "rgba(128,128,128,0.12)" }}>
                <div style={{ fontSize: 12, opacity: 0.75, marginBottom: 4 }}>外链地址：</div>
                <div style={{ wordBreak: "break-all", fontSize: 13, fontFamily: "monospace" }}>
                  {shareResult.share_url}
                </div>
                {shareResult.password && (
                  <div style={{ fontSize: 12, marginTop: 4 }}>提取密码：{shareResult.password}</div>
                )}
                <div style={{ display: "flex", gap: 8, marginTop: 10, flexWrap: "wrap" }}>
                  <button
                    type="button"
                    className="btn-primary"
                    onClick={() => {
                      const text = shareResult.password
                        ? `${shareResult.share_url} (密码: ${shareResult.password})`
                        : shareResult.share_url;
                      void navigator.clipboard?.writeText(text);
                      setSyncMessage("已复制共享外链到剪贴板");
                    }}
                  >
                    复制链接
                  </button>
                  {shareResult.fallback_web_url && (
                    <a
                      href={shareResult.fallback_web_url}
                      target="_blank"
                      rel="noreferrer"
                      className="btn-account"
                      style={{ textDecoration: "none", display: "inline-flex", alignItems: "center" }}
                    >
                      打开 Web 分享页
                    </a>
                  )}
                  <button
                    type="button"
                    className="btn-toolbar-danger"
                    disabled={shareLoading}
                    onClick={() => {
                      setShareLoading(true);
                      setShareError(null);
                      void revokeShareLink(activeNote.kb_id, activeNote.note_id, shareResult.share_id)
                        .then(() => {
                          setShareResult(null);
                          setSyncMessage("已撤销该笔记的共享外链");
                        })
                        .catch((err) => setShareError(`撤销失败：${String(err)}`))
                        .finally(() => setShareLoading(false));
                    }}
                  >
                    撤销共享
                  </button>
                </div>
              </div>
            )}
            <div style={{ display: "flex", justifyContent: "flex-end", gap: 8, marginTop: 16 }}>
              <button
                type="button"
                className="btn-account"
                onClick={() => setShowShareModal(false)}
              >
                关闭
              </button>
              <button
                type="button"
                className="btn-primary"
                disabled={shareLoading}
                onClick={() => {
                  setShareLoading(true);
                  setShareError(null);
                  const days = shareExpireDays.trim() ? Number(shareExpireDays.trim()) : null;
                  void createShareLink(
                    activeNote.kb_id,
                    activeNote.note_id,
                    sharePassword.trim() || null,
                    days && Number.isFinite(days) && days > 0 ? days : null
                  )
                    .then((res) => {
                      if (res) {
                        setShareResult(res);
                        setSyncMessage("已生成共享外链");
                      }
                    })
                    .catch((err) => setShareError(`生成失败：${String(err)}`))
                    .finally(() => setShareLoading(false));
                }}
              >
                {shareLoading ? "处理中…" : shareResult ? "重新生成" : "生成外链"}
              </button>
            </div>
          </div>
        </div>
      )}
      {showRevisions && activeNote && (
        <RevisionsModal
          noteTitle={activeNote.title}
          revisions={revisions}
          loading={revisionsLoading}
          selectedRevId={selectedRevId}
          previewBody={revPreviewBody}
          canRestore={!isReadOnly}
          onSelectRevision={(revId) => {
            setSelectedRevId(revId);
            void fetchRevision(activeNote.kb_id, activeNote.note_id, revId)
              .then((snap) => setRevPreviewBody(snap?.body ?? ""))
              .catch((err) => setSyncMessage(`拉取快照失败：${String(err)}`));
          }}
          onRestoreRevision={() => {
            if (!revPreviewBody || isReadOnly) return;
            handleBodyChange(revPreviewBody);
            setShowRevisions(false);
            setSyncMessage("已恢复所选历史版本到本地编辑区");
          }}
          onClose={() => setShowRevisions(false)}
        />
      )}
    </div>
  );
}
