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

function isTauriEnv(): boolean {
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

export async function syncKb(kbId: string): Promise<void> {
  if (isTauriEnv()) {
    const { invoke } = await import("@tauri-apps/api/core");
    await invoke("sync_kb", { kbId });
  }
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
