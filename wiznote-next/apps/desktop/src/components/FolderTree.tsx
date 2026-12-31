import { useMemo, useState } from "react";
import type { FolderItem, NoteItem } from "../services/coreBridge";

interface TreeNode {
  path: string;
  name: string;
  children: TreeNode[];
  directCount: number;
  recursiveCount: number;
}

interface FolderTreeProps {
  folders: FolderItem[];
  notes: NoteItem[];
  activeFolderPath: string; // "" means all notes in current KB
  onSelectFolder: (path: string) => void;
  canCreateFolder: boolean;
  onCreateFolder: (parentPath: string, name: string) => void;
  onRenameFolder?: (oldPath: string, newPath: string) => void;
  onDeleteFolder?: (path: string) => void;
}

function normalizePath(p: string): string {
  if (!p || p === "/") return "/";
  const withLead = p.startsWith("/") ? p : `/${p}`;
  return withLead.endsWith("/") ? withLead.slice(0, -1) : withLead;
}

function buildTree(folders: FolderItem[], notes: NoteItem[]): TreeNode[] {
  const map = new Map<string, TreeNode>();

  const ensureNode = (rawPath: string): TreeNode => {
    const path = normalizePath(rawPath);
    const existing = map.get(path);
    if (existing) return existing;
    const parts = path.split("/").filter(Boolean);
    const name = parts[parts.length - 1] ?? "根目录";
    const node: TreeNode = {
      path,
      name,
      children: [],
      directCount: 0,
      recursiveCount: 0,
    };
    map.set(path, node);
    if (parts.length > 1) {
      const parentPath = "/" + parts.slice(0, -1).join("/");
      const parent = ensureNode(parentPath);
      if (!parent.children.some((c) => c.path === node.path)) {
        parent.children.push(node);
      }
    }
    return node;
  };

  for (const f of folders) {
    ensureNode(f.path);
  }
  for (const n of notes) {
    const p = normalizePath(n.folder_path);
    if (p !== "/") {
      const node = ensureNode(p);
      node.directCount += 1;
    }
  }

  const calcCount = (node: TreeNode): number => {
    node.children.sort((a, b) => a.name.localeCompare(b.name, "zh-CN"));
    let total = node.directCount;
    for (const child of node.children) {
      total += calcCount(child);
    }
    node.recursiveCount = total;
    return total;
  };

  const roots = Array.from(map.values()).filter((n) => {
    const parts = n.path.split("/").filter(Boolean);
    return parts.length === 1;
  });
  roots.sort((a, b) => a.name.localeCompare(b.name, "zh-CN"));
  for (const r of roots) {
    calcCount(r);
  }
  return roots;
}

export function FolderTree({
  folders,
  notes,
  activeFolderPath,
  onSelectFolder,
  canCreateFolder,
  onCreateFolder,
  onRenameFolder,
  onDeleteFolder,
}: FolderTreeProps) {
  const [expanded, setExpanded] = useState<Set<string>>(
    () => new Set(["/工作日志", "/工作日志/2026", "/项目", "/规范"])
  );
  const [creating, setCreating] = useState(false);
  const [newFolderName, setNewFolderName] = useState("");

  const tree = useMemo(() => buildTree(folders, notes), [folders, notes]);

  const toggle = (path: string) => {
    setExpanded((prev) => {
      const next = new Set(prev);
      if (next.has(path)) next.delete(path);
      else next.add(path);
      return next;
    });
  };

  const submitCreate = () => {
    const clean = newFolderName.trim().replace(/\//g, "");
    if (!clean) return;
    const parent = activeFolderPath || "/";
    onCreateFolder(parent, clean);
    if (parent !== "/") {
      setExpanded((prev) => new Set(prev).add(parent));
    }
    setNewFolderName("");
    setCreating(false);
  };

  const handleRenameClick = (node: TreeNode) => {
    if (!onRenameFolder) return;
    const nextName = window.prompt("重命名目录为：", node.name)?.trim().replace(/\//g, "");
    if (!nextName || nextName === node.name) return;
    const parts = node.path.split("/").filter(Boolean);
    parts[parts.length - 1] = nextName;
    const newPath = "/" + parts.join("/");
    onRenameFolder(node.path, newPath);
  };

  const handleDeleteClick = (node: TreeNode) => {
    if (!onDeleteFolder) return;
    const msg =
      node.recursiveCount > 0
        ? `目录「${node.name}」下包含 ${node.recursiveCount} 篇笔记，确定删除该目录吗？`
        : `确定删除目录「${node.name}」吗？`;
    if (!window.confirm(msg)) return;
    onDeleteFolder(node.path);
  };

  const renderNode = (node: TreeNode, depth: number) => {
    const isExpanded = expanded.has(node.path);
    const hasChildren = node.children.length > 0;
    const isActive = activeFolderPath === node.path;

    return (
      <div key={node.path}>
        <div
          className={`tree-row ${isActive ? "active" : ""}`}
          style={{ paddingLeft: `${8 + depth * 14}px` }}
          onClick={() => onSelectFolder(node.path)}
        >
          <button
            type="button"
            className="tree-chevron"
            onClick={(e) => {
              e.stopPropagation();
              if (hasChildren) toggle(node.path);
            }}
          >
            {hasChildren ? (isExpanded ? "▾" : "▸") : "·"}
          </button>
          <span className="tree-label" title={node.path}>
            {node.name}
          </span>
          {canCreateFolder && (onRenameFolder || onDeleteFolder) && (
            <span className="tree-hover-actions" onClick={(e) => e.stopPropagation()}>
              {onRenameFolder && (
                <button
                  type="button"
                  className="tree-mini-btn"
                  title="重命名目录"
                  onClick={() => handleRenameClick(node)}
                >
                  ✎
                </button>
              )}
              {onDeleteFolder && (
                <button
                  type="button"
                  className="tree-mini-btn danger"
                  title="删除目录"
                  onClick={() => handleDeleteClick(node)}
                >
                  ×
                </button>
              )}
            </span>
          )}
          <span className="tree-count">{node.recursiveCount}</span>
        </div>
        {hasChildren &&
          isExpanded &&
          node.children.map((child) => renderNode(child, depth + 1))}
      </div>
    );
  };

  return (
    <div className="folder-tree">
      <div className="section-header-row">
        <span className="section-label">目录</span>
        {canCreateFolder && (
          <button
            type="button"
            className="icon-btn"
            title="新建目录"
            onClick={() => setCreating((v) => !v)}
          >
            +
          </button>
        )}
      </div>

      {creating && (
        <div className="create-folder-row">
          <input
            type="text"
            placeholder="目录名称"
            value={newFolderName}
            onChange={(e) => setNewFolderName(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter") submitCreate();
              if (e.key === "Escape") setCreating(false);
            }}
            autoFocus
          />
          <button type="button" onClick={submitCreate}>
            确定
          </button>
        </div>
      )}

      <div
        className={`tree-row ${activeFolderPath === "" ? "active" : ""}`}
        style={{ paddingLeft: "8px" }}
        onClick={() => onSelectFolder("")}
      >
        <span className="tree-chevron">▪</span>
        <span className="tree-label">全部笔记</span>
        <span className="tree-count">{notes.length}</span>
      </div>

      {tree.map((node) => renderNode(node, 0))}
    </div>
  );
}
