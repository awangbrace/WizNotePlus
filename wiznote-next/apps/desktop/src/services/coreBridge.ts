export type KbKind = "personal" | "group";
export type NoteFormat = "md" | "html_legacy";

export interface KnowledgeBase {
  kb_id: string;
  kind: KbKind;
  name: string;
  is_read_only: boolean;
}

export interface FolderItem {
  kb_id: string;
  path: string;
  name: string;
  parent_path: string;
}

export interface TagItem {
  kb_id: string;
  tag_id: string;
  name: string;
}

export interface NoteItem {
  kb_id: string;
  note_id: string;
  folder_path: string;
  title: string;
  format: NoteFormat;
  body: string;
  updated_at: string;
  /** Timestamp when user last opened this note locally; undefined/empty means unread. */
  last_opened_at?: string;
  tag_ids: string[];
  is_deleted?: boolean;
  dirty?: boolean;
  conflict_of?: string | null;
}

export interface SearchHit {
  kb_id: string;
  note_id: string;
  title: string;
  folder_path: string;
  snippet: string;
}

export interface LoginPayload {
  serverUrl: string;
  userId: string;
  password: string;
  tlsCaPem?: string;
  tlsFingerprint?: string;
  trustSelfSigned?: boolean;
}

export interface SessionInfo {
  accountId: string;
  serverUrl: string;
  userId: string;
  isOfflineDemo: boolean;
}

export interface SyncReport {
  kb_id: string;
  folders_updated: number;
  tags_updated: number;
  notes_updated: number;
  deleted_applied: number;
  ops_flushed: number;
}

export interface FlushReport {
  succeeded: number;
  failed: number;
  conflicts: number;
  skipped: number;
}

export interface PendingOpRecord {
  op_id: string;
  idempotency_key: string;
  kb_id: string;
  entity_type: string;
  entity_id: string;
  op_type: string;
  retry_count: number;
  last_error?: string | null;
}

interface RawNoteRecord {
  kb_id: string;
  note_id: string;
  folder_path: string;
  title: string;
  format: NoteFormat;
  body: string;
  updated_at: number;
  last_opened_at?: number | null;
  tag_ids: string[];
  is_deleted?: boolean;
  dirty?: boolean;
  conflict_of?: string | null;
}

function formatEpoch(ms?: number | null): string {
  if (!ms || ms <= 0) return "";
  const d = new Date(ms);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function toNoteItem(raw: RawNoteRecord): NoteItem {
  return {
    kb_id: raw.kb_id,
    note_id: raw.note_id,
    folder_path: raw.folder_path,
    title: raw.title,
    format: raw.format,
    body: raw.body,
    updated_at: formatEpoch(raw.updated_at),
    last_opened_at: raw.last_opened_at ? formatEpoch(raw.last_opened_at) : undefined,
    tag_ids: raw.tag_ids ?? [],
    is_deleted: raw.is_deleted,
    dirty: raw.dirty,
    conflict_of: raw.conflict_of,
  };
}

export function isTauriEnv(): boolean {
  return typeof window !== "undefined" && "__TAURI_INTERNALS__" in window;
}

export async function loginAccount(payload: LoginPayload): Promise<SessionInfo> {
  if (isTauriEnv()) {
    const { invoke } = await import("@tauri-apps/api/core");
    return invoke<SessionInfo>("login", { req: payload });
  }
  return {
    accountId: `local:${payload.userId.toLowerCase()}`,
    serverUrl: payload.serverUrl.trim(),
    userId: payload.userId.trim(),
    isOfflineDemo: true,
  };
}

export async function listKbs(): Promise<KnowledgeBase[]> {
  if (!isTauriEnv()) return [];
  const { invoke } = await import("@tauri-apps/api/core");
  return invoke<KnowledgeBase[]>("list_kbs");
}

export async function listFolders(kbId: string): Promise<FolderItem[]> {
  if (!isTauriEnv()) return [];
  const { invoke } = await import("@tauri-apps/api/core");
  return invoke<FolderItem[]>("list_folders", { kbId });
}

export async function listTags(kbId: string): Promise<TagItem[]> {
  if (!isTauriEnv()) return [];
  const { invoke } = await import("@tauri-apps/api/core");
  return invoke<TagItem[]>("list_tags", { kbId });
}

export async function listNotes(kbId: string, includeDeleted = true): Promise<NoteItem[]> {
  if (!isTauriEnv()) return [];
  const { invoke } = await import("@tauri-apps/api/core");
  const raw = await invoke<RawNoteRecord[]>("list_notes", { kbId, includeDeleted });
  return raw.map(toNoteItem);
}

export async function fetchNote(kbId: string, noteId: string): Promise<NoteItem | null> {
  if (!isTauriEnv()) return null;
  const { invoke } = await import("@tauri-apps/api/core");
  const raw = await invoke<RawNoteRecord>("fetch_note", { kbId, noteId });
  return toNoteItem(raw);
}

export async function saveNote(input: {
  kb_id: string;
  note_id?: string;
  folder_path: string;
  title: string;
  body: string;
  tag_ids?: string[];
}): Promise<NoteItem | null> {
  if (!isTauriEnv()) return null;
  const { invoke } = await import("@tauri-apps/api/core");
  const raw = await invoke<RawNoteRecord>("save_note", {
    input: {
      kb_id: input.kb_id,
      note_id: input.note_id ?? null,
      folder_path: input.folder_path,
      title: input.title,
      body: input.body,
      tag_ids: input.tag_ids ?? [],
    },
  });
  return toNoteItem(raw);
}

export async function createFolderRemote(kbId: string, path: string): Promise<FolderItem | null> {
  if (!isTauriEnv()) return null;
  const { invoke } = await import("@tauri-apps/api/core");
  return invoke<FolderItem>("create_folder", { kbId, path });
}

export async function deleteNoteRemote(kbId: string, noteId: string): Promise<void> {
  if (!isTauriEnv()) return;
  const { invoke } = await import("@tauri-apps/api/core");
  await invoke("delete_note", { kbId, noteId });
}

export async function restoreNoteRemote(kbId: string, noteId: string): Promise<void> {
  if (!isTauriEnv()) return;
  const { invoke } = await import("@tauri-apps/api/core");
  await invoke("restore_note", { kbId, noteId });
}

export async function convertLegacyCopyRemote(
  sourceKbId: string,
  noteId: string,
  targetKbId: string
): Promise<NoteItem | null> {
  if (!isTauriEnv()) return null;
  const { invoke } = await import("@tauri-apps/api/core");
  const raw = await invoke<RawNoteRecord>("convert_legacy_copy", {
    sourceKbId,
    noteId,
    targetKbId,
  });
  return toNoteItem(raw);
}

export async function markNoteOpenedRemote(kbId: string, noteId: string): Promise<void> {
  if (!isTauriEnv()) return;
  const { invoke } = await import("@tauri-apps/api/core");
  await invoke("mark_note_opened", { kbId, noteId });
}

export async function listPendingOps(kbId?: string): Promise<PendingOpRecord[]> {
  if (!isTauriEnv()) return [];
  const { invoke } = await import("@tauri-apps/api/core");
  return invoke<PendingOpRecord[]>("list_pending_ops", { kbId: kbId ?? null });
}

export async function flushPendingOps(): Promise<FlushReport> {
  if (!isTauriEnv()) {
    return { succeeded: 0, failed: 0, conflicts: 0, skipped: 0 };
  }
  const { invoke } = await import("@tauri-apps/api/core");
  return invoke<FlushReport>("flush_pending_ops");
}

export async function searchNotes(
  kbId: string | null,
  query: string
): Promise<SearchHit[]> {
  if (isTauriEnv()) {
    const { invoke } = await import("@tauri-apps/api/core");
    return invoke<SearchHit[]>("search_notes", { kbId, query, limit: 50 });
  }
  return [];
}

export async function syncKb(kbId: string): Promise<SyncReport | null> {
  if (isTauriEnv()) {
    const { invoke } = await import("@tauri-apps/api/core");
    return invoke<SyncReport>("sync_kb", { kbId });
  }
  return null;
}

export async function checkNoteWritable(
  kbId: string,
  format: NoteFormat,
  noteId: string
): Promise<boolean> {
  if (isTauriEnv()) {
    const { invoke } = await import("@tauri-apps/api/core");
    try {
      await invoke("check_note_writable", { kbId, format, noteId });
      return true;
    } catch {
      return false;
    }
  }
  return format === "md";
}
