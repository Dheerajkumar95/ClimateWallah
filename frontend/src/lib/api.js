import axios from "axios";

const runtimeDefault =
  typeof window !== "undefined"
    ? (!["localhost", "127.0.0.1"].includes(window.location.hostname)
        ? window.location.origin
        : `${window.location.protocol}//${window.location.hostname}:8000`)
    : "http://127.0.0.1:8000";

export const BACKEND = (
  process.env.REACT_APP_BACKEND_URL || runtimeDefault
).replace(/\/+$/, "");

export const API = `${BACKEND}/api`;

export function getCookie(name) {
  if (typeof document === "undefined") return null;
  const entry = document.cookie.split(";").map(value => value.trim())
    .find(value => value.startsWith(`${name}=`));
  if (!entry) return null;
  try {
    return decodeURIComponent(entry.slice(name.length + 1)) || null;
  } catch {
    return null;
  }
}

/**
 * Converts every upload URL to the configured backend URL.
 *
 * It also fixes old MongoDB records containing:
 * http://localhost:3000/api/uploads/...
 */
export function resolveUploadUrl(value = "") {
  if (!value) return "";

  try {
    const parsed = new URL(value, window.location.origin);

    if (parsed.pathname.startsWith("/api/uploads/")) {
      return `${BACKEND}${parsed.pathname}${parsed.search}${parsed.hash}`;
    }

    return parsed.href;
  } catch {
    if (value.startsWith("/api/uploads/")) {
      return `${BACKEND}${value}`;
    }

    if (value.startsWith("api/uploads/")) {
      return `${BACKEND}/${value}`;
    }

    return value;
  }
}

// Authenticated API
export const api = axios.create({
  baseURL: API,
  withCredentials: true,
});

const writeMethods = new Set(["post", "put", "patch", "delete"]);
const publicWrites = new Set([
  "/auth/login", "/auth/logout", "/admin/auth/login", "/admin/auth/logout",
  "/auth/client/register", "/auth/client/verify-otp", "/auth/client/resend-otp",
  "/auth/reviewer/register", "/auth/reviewer/verify-otp", "/auth/reviewer/resend-otp",
  "/auth/password/forgot", "/auth/password/resend", "/auth/password/reset",
  "/energy/auditor/apply", "/energy/auditor/verify",
]);
const sessionWrites = new Set([
  "/auth/login", "/auth/logout", "/admin/auth/login", "/admin/auth/logout",
  "/auth/client/verify-otp", "/auth/reviewer/verify-otp", "/energy/auditor/verify",
]);
let sessionKey = null;
let sessionVersion = 0;
let recoveredCsrfToken = null;
let csrfRequest = null;

function clearCsrfRecovery() {
  sessionVersion += 1;
  recoveredCsrfToken = null;
  csrfRequest = null;
}

// AuthProvider calls this only after accepting the latest session response.
export function setCsrfSession(user) {
  const next = user?.id && user?.role ? `${user.role}:${user.id}` : null;
  if (next !== sessionKey) {
    sessionKey = next;
    clearCsrfRecovery();
  }
}

function requestPath(config) {
  try {
    const origin = typeof window === "undefined" ? "http://localhost" : window.location.origin;
    const base = new URL(API, origin);
    const target = new URL(api.getUri(config), origin);
    const prefix = base.pathname.replace(/\/+$/, "");
    // Never attach an API token to an absolute URL for a different service.
    if (target.origin !== base.origin || !target.pathname.startsWith(`${prefix}/`)) return null;
    return target.pathname.slice(prefix.length).replace(/\/+$/, "");
  } catch {
    return null;
  }
}

function sessionChanged(config) {
  const error = new Error("Your signed-in account changed. Reload the page before saving again.");
  error.config = config;
  error.response = {status: 401, data: {detail: error.message}};
  return error;
}

function assertSameSession(config) {
  if (config._csrfSessionVersion !== sessionVersion || config._csrfSessionKey !== sessionKey) {
    throw sessionChanged(config);
  }
}

async function loadCsrfToken(config) {
  assertSameSession(config);
  if (!csrfRequest) {
    const version = sessionVersion;
    const expected = sessionKey;
    // This GET is authenticated by the API's cookies even when the frontend
    // cannot read them (for example www frontend + apex API).
    const pending = api.get("/auth/csrf", {timeout: 15000}).then(({data}) => {
      if (version !== sessionVersion || expected !== sessionKey) throw sessionChanged(config);
      const actual = data?.user_id && data?.role ? `${data.role}:${data.user_id}` : null;
      if (expected && actual !== expected) throw sessionChanged(config);
      if (typeof data?.csrf_token !== "string" || !data.csrf_token || data.csrf_token.length > 512) {
        throw new Error("Your security session could not be refreshed. Sign in again and retry.");
      }
      recoveredCsrfToken = data.csrf_token;
      return recoveredCsrfToken;
    }).finally(() => {
      if (csrfRequest === pending) csrfRequest = null;
    });
    csrfRequest = pending;
  }
  const token = await csrfRequest;
  assertSameSession(config);
  return token;
}

api.interceptors.request.use(async (config) => {
  const method = (config.method || "get").toLowerCase();
  if (!writeMethods.has(method)) return config;
  const path = requestPath(config);
  if (!path) return config;
  if (sessionWrites.has(path)) clearCsrfRecovery();
  if (publicWrites.has(path) || path.startsWith("/public/")) return config;

  if (config._csrfSessionVersion == null) {
    config._csrfSessionVersion = sessionVersion;
    config._csrfSessionKey = sessionKey;
  }
  assertSameSession(config);
  const token = recoveredCsrfToken || getCookie("csrf_token") || await loadCsrfToken(config);
  config.headers = config.headers || {};
  config.headers["X-CSRF-Token"] = token;
  config._csrfSentToken = token;
  return config;
});

api.interceptors.response.use(response => response, async error => {
  const config = error.config;
  const path = config && requestPath(config);
  const csrfRejected = error.response?.status === 403 && error.response?.data?.detail === "Invalid CSRF token";
  if (!config || !path || !writeMethods.has((config.method || "get").toLowerCase()) ||
      publicWrites.has(path) || path.startsWith("/public/") || !csrfRejected || config._csrfRetried) {
    throw error;
  }
  assertSameSession(config);
  config._csrfRetried = true;
  // Only the explicit pre-handler CSRF rejection is replayable. Network errors,
  // permission failures and business-rule errors must never replay a write.
  if (!recoveredCsrfToken || recoveredCsrfToken === config._csrfSentToken) {
    recoveredCsrfToken = null;
    await loadCsrfToken(config);
  }
  assertSameSession(config);
  return api.request(config);
});

// Public API
export const publicApi = axios.create({
  baseURL: `${API}/public`,
});

export function apiError(detail) {
  if (detail == null) {
    return "Something went wrong. Please try again.";
  }

  if (typeof detail === "string") {
    return detail;
  }

  if (Array.isArray(detail)) {
    return detail
      .map((error) => (error?.msg ? error.msg : JSON.stringify(error)))
      .join(" ");
  }

  if (detail?.msg) {
    return detail.msg;
  }

  return String(detail);
}
