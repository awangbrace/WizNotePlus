import { FormEvent, useState } from "react";
import type { LoginPayload } from "../services/coreBridge";

const DEFAULT_SERVER_URL = "https://120.26.116.164:9005";
const LS_SERVER_URL = "wiznote_next_last_server_url";
const LS_USER_ID = "wiznote_next_last_user_id";
const LS_TRUST_SELF_SIGNED = "wiznote_next_last_trust_self_signed";

interface LoginModalProps {
  onLogin: (payload: LoginPayload) => Promise<void>;
  onCancel?: () => void;
  initialServerUrl?: string;
  initialUserId?: string;
}

function readLocal(key: string): string {
  try {
    return window.localStorage.getItem(key) ?? "";
  } catch {
    return "";
  }
}

function writeLocal(key: string, value: string): void {
  try {
    window.localStorage.setItem(key, value);
  } catch {
    // ignore storage errors in restricted webviews
  }
}

export function LoginModal({
  onLogin,
  onCancel,
  initialServerUrl = "",
  initialUserId = "",
}: LoginModalProps) {
  const savedUrl = readLocal(LS_SERVER_URL);
  const savedUser = readLocal(LS_USER_ID);
  const savedTrust = readLocal(LS_TRUST_SELF_SIGNED) === "true";

  const [serverUrl, setServerUrl] = useState(
    initialServerUrl || savedUrl || DEFAULT_SERVER_URL
  );
  const [userId, setUserId] = useState(initialUserId || savedUser || "");
  const [password, setPassword] = useState("");
  const [showTls, setShowTls] = useState(savedTrust);
  const [tlsCaPem, setTlsCaPem] = useState("");
  const [tlsFingerprint, setTlsFingerprint] = useState("");
  const [trustSelfSigned, setTrustSelfSigned] = useState(savedTrust);
  const [error, setError] = useState("");
  const [submitting, setSubmitting] = useState(false);

  const handleSubmit = async (e: FormEvent) => {
    e.preventDefault();
    if (!serverUrl.trim() || !userId.trim() || !password) {
      setError("请填写服务器地址、账号和密码");
      return;
    }
    const cleanUrl = serverUrl.trim();
    const cleanUser = userId.trim();
    // Remember non-sensitive login defaults (never password)
    writeLocal(LS_SERVER_URL, cleanUrl);
    writeLocal(LS_USER_ID, cleanUser);
    writeLocal(LS_TRUST_SELF_SIGNED, trustSelfSigned ? "true" : "false");

    setError("");
    setSubmitting(true);
    try {
      await onLogin({
        serverUrl: cleanUrl,
        userId: cleanUser,
        password,
        tlsCaPem: tlsCaPem.trim() || undefined,
        tlsFingerprint: tlsFingerprint.trim() || undefined,
        trustSelfSigned,
      });
    } catch (err) {
      setError(
        typeof err === "string"
          ? err
          : err instanceof Error
            ? err.message
            : "登录失败"
      );
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="modal-backdrop">
      <div className="login-card">
        <div className="login-header">
          <h2>登录 WizNote Next</h2>
          <p>兼容现有 Docker wizserver，后期可无缝切换自研 Server。</p>
        </div>

        <form onSubmit={handleSubmit} className="login-form">
          <label>
            <span>服务器地址</span>
            <input
              type="url"
              placeholder="https://your-server:9005"
              value={serverUrl}
              onChange={(e) => setServerUrl(e.target.value)}
            />
          </label>
          <label>
            <span>账号 / 邮箱</span>
            <input
              type="text"
              placeholder="user@example.com"
              value={userId}
              onChange={(e) => setUserId(e.target.value)}
            />
          </label>
          <label>
            <span>密码</span>
            <input
              type="password"
              placeholder="仅通过系统凭据库保管，不写入明文 SQLite"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
            />
          </label>

          <button
            type="button"
            className="tls-toggle"
            onClick={() => setShowTls((v) => !v)}
          >
            {showTls ? "▾" : "▸"} 自签证书 / TLS Pinning（可选）
          </button>

          {showTls && (
            <div className="tls-panel">
              <label style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
                <input
                  type="checkbox"
                  checked={trustSelfSigned}
                  onChange={(e) => setTrustSelfSigned(e.target.checked)}
                />
                <span>信任自签名 HTTPS 证书（仅用于私有服务器）</span>
              </label>
              <label>
                <span>自定义 CA 证书（PEM）</span>
                <textarea
                  rows={3}
                  placeholder="-----BEGIN CERTIFICATE----- ..."
                  value={tlsCaPem}
                  onChange={(e) => setTlsCaPem(e.target.value)}
                />
              </label>
              <label>
                <span>或 SHA-256 指纹</span>
                <input
                  type="text"
                  placeholder="AA:BB:CC:..."
                  value={tlsFingerprint}
                  onChange={(e) => setTlsFingerprint(e.target.value)}
                />
              </label>
            </div>
          )}

          {error && <div className="login-error">{error}</div>}

          <div className="login-actions">
            {onCancel && (
              <button type="button" className="btn-secondary" onClick={onCancel}>
                离线预览
              </button>
            )}
            <button type="submit" className="btn-primary" disabled={submitting}>
              {submitting ? "登录中…" : "登录"}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
