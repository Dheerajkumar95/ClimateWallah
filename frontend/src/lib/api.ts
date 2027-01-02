import {installSession} from "./session";
import {sessionWrite} from "./errors";
export {apiError} from "./errors";
import axios, {type AxiosError} from "axios";

const runtimeDefault =
  typeof window !== "undefined"
    ? (process.env.NODE_ENV === "production" || !["localhost", "127.0.0.1"].includes(window.location.hostname)
        ? window.location.origin
        : `${window.location.protocol}//${window.location.hostname}:8000`)
    : "http://127.0.0.1:8000";

export const BACKEND = (
  process.env.REACT_APP_BACKEND_URL || runtimeDefault
).replace(/\/+$/, "");

export const API = `${BACKEND}/api`;

export function getCookie(name: string) {
  const match = document.cookie.match(new RegExp(`(^| )${name}=([^;]+)`));

  return match ? decodeURIComponent(match[2]) : null;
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

// Share only concurrent lookups. Never replay a write or cache a token across sessions.
let sessionRequest: Promise<string> | undefined;
function csrfForSession() {
  if (!sessionRequest) {
    sessionRequest = api.get<{csrf_token:string}>("/auth/csrf")
      .then(({data}) => data.csrf_token)
      .finally(() => { sessionRequest = undefined; });
  }
  return sessionRequest;
}

api.interceptors.request.use(async (config) => {
  const method = (config.method || "get").toLowerCase();

  if (config.url && ["post", "put", "patch", "delete"].includes(method)) {
    const url = new URL(config.url, API + "/");
    if (url.origin !== new URL(API).origin) return config;
    let token = getCookie("csrf_token");
    if ((sessionWrite(config.url) || config.url === "/auth/logout") && (!token || url.origin !== window.location.origin)) {
      token = await csrfForSession();
    }

    if (token) {
      config.headers = config.headers || {};
      config.headers["X-CSRF-Token"] = token;
    }
  }

  return config;
});

installSession(api, API, () => new URL(API).origin === window.location.origin ? getCookie("csrf_token") : null);

// Public API
export const publicApi = axios.create({
  baseURL: `${API}/public`,
});

/** A rejected request as seen by a page. The response is missing after a network failure. */
export type ApiFailure = Partial<AxiosError<{detail?: unknown}>>;
